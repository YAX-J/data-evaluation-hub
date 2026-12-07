package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.multipart.MultipartFile;

/** 有界上传与入队协调，S3 写入失败不创建模拟成功任务，数据库失败清理本次源对象。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class DatasetImportService {

    /** 最大输入大小为一百 MiB。 */
    public static final long MAX_UPLOAD = 100L * 1024 * 1024;

    /** 同步主体与项目授权。 */
    private final ProjectAccessService access;

    /** 项目资源查找。 */
    private final DatasetService datasets;

    /** 格式检查。 */
    private final DatasetFiles files;

    /** 真实私有对象存储。 */
    private final DatasetObjectStore store;

    /** 短时数据库事务。 */
    private final DatasetImportTransactions transactions;

    /** 真实任务归属。 */
    private final TaskMapper tasks;

    /** 按真实资源归属请求取消。 */
    private final TaskService taskService;

    /**
     * 校验当前数据集绑定后取消导入。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param id 导入任务。
     * @return 实际取消状态。
     */
    public TaskRunVO cancel(
            String project,
            String dataset,
            String id) {
        status(project, dataset, id);
        return taskService.command(project, id, "cancel");
    }

    /**
     * 流式存储上传，校验实际长度和内容摘要后提交真实任务。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param key 幂等键。
     * @param options 受校验选项。
     * @param file 上传流。
     * @return 真正排队的任务。
     */
    public TaskRunVO upload(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String key,
            @NotNull @Valid DatasetImportRequest options,
            @NotNull MultipartFile file) {
        access.require(project, Permission.DATASET_WRITE);
        datasets.get(project, dataset);
        var format = files.format(file.getOriginalFilename());

        if (file.isEmpty() || file.getSize() > MAX_UPLOAD) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "上传文件不能为空且不能超过一百 MiB");
        }
        store.requirePrivateVersionedBucket();
        Path path = null;
        String sourceKey = null;
        String sourceVersion = null;
        boolean retained = false;

        try {
            path = Files.createTempFile("hub-source-", "." + format);
            var digest = MessageDigest.getInstance("SHA-256");
            long size = 0;

            try (var input = file.getInputStream();
                    var output = Files.newOutputStream(path)) {
                var buffer = new byte[65536];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    size += length;

                    if (size > MAX_UPLOAD) {
                        throw new HubException(ErrorCode.INVALID_ARGUMENT, "上传文件超过一百 MiB");
                    }
                    digest.update(buffer, 0, length);
                    output.write(buffer, 0, length);
                }
            }
            if (size == 0) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "上传文件不能为空");
            }

            var version = UUID.randomUUID().toString();
            long expansionBudget = files.expansionBound(path, format);
            sourceKey =
                    store.prefix(project, dataset, version)
                            + "source-"
                            + UUID.randomUUID()
                            + "."
                            + format;
            sourceVersion = store.put(sourceKey, path);
            var payload = new LinkedHashMap<String, Object>();
            payload.put("datasetId", dataset);
            payload.put("versionId", version);
            payload.put("sourceKey", sourceKey);
            payload.put("sourceVersionId", sourceVersion);
            payload.put("sourceSize", size);
            payload.put("inputHash", HexFormat.of().formatHex(digest.digest()));
            payload.put("format", format);
            payload.put("options", options);
            long budget = size + expansionBudget;
            var result =
                    transactions.enqueue(
                            project,
                            dataset,
                            key,
                            new TaskSubmitRequest(
                                    TaskType.DATASET_IMPORT,
                                    "数据导入 " + options.getVersion(),
                                    payload,
                                    budget,
                                    0L),
                            options);
            retained =
                    TaskConverter.row(tasks.find(project, result.getId(), false))
                            .orElseThrow()
                            .getPayload()
                            .get("versionId")
                            .equals(version);

            return result;
        } catch (HubException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "导入暂存失败");
        } finally {
            if (!retained && sourceKey != null && sourceVersion != null) {
                try {
                    store.remove(sourceKey, sourceVersion);
                } catch (HubException exception) {
                    // 不覆盖原始失败状态；唯一随机暂存键不会被任何版本引用。
                }
            }
            if (path != null) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException exception) {
                    // 本机随机临时文件不会被当作已导入内容。
                }
            }
        }
    }

    /**
     * 导入查询继续校验数据集归属，不能用任务标识绕过资源边界。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param id 任务标识。
     * @return 实际任务状态。
     */
    public TaskRunVO status(
            String project,
            String dataset,
            String id) {
        access.require(project, Permission.PROJECT_READ);
        datasets.get(project, dataset);

        return TaskConverter.row(tasks.find(project, id, false))
                .filter(
                        task ->
                                task.getView().getType() == TaskType.DATASET_IMPORT
                                        && dataset.equals(task.getPayload().get("datasetId")))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "该数据集导入任务不存在"))
                .getView();
    }
}
