package com.hub.controlplane.service.impl.dataset;

import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.dataset.DatasetFiles;
import com.hub.controlplane.service.dataset.DatasetFingerprint;
import com.hub.controlplane.service.dataset.DatasetService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.dto.dataset.DatasetRefRequest;
import com.hub.core.dto.dataset.DatasetReviewRequest;
import com.hub.core.dto.dataset.DatasetWriteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetDiffVO;
import com.hub.core.vo.dataset.DatasetRefVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 数据集服务层的租户校验、人工发布审核与不可变版本规则。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class DatasetServiceImpl implements DatasetService {

    /** 每个公开读写入口独立授权。 */
    private final ProjectAccessService access;

    /** 控制面数据集持久化。 */
    private final DatasetMapper datasets;

    /** 同事务审计。 */
    private final ProjectMapper projects;

    /** 当前真实主体。 */
    private final AccountService accounts;

    /** 实际任务完成状态。 */
    private final TaskMapper tasks;

    /** 完整目录摘要计算。 */
    private final DatasetFingerprint fingerprint;

    /** 私有对象存储。 */
    private final DatasetObjectStore store;

    /** 有界 Parquet 读取。 */
    private final DatasetFiles files;

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVO create(String project, DatasetWriteRequest request) {
        access.require(project, Permission.DATASET_WRITE, true);
        var id = UUID.randomUUID().toString();
        datasets.insert(project, id, request);
        projects.audit(project, accounts.current().getId(), "DATASET_CREATED", id);

        return requiredDataset(project, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public DatasetVO get(String project, String dataset) {
        access.require(project, Permission.PROJECT_READ);
        return requiredDataset(project, dataset);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetVO> list(
            String project,
            String query,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        var term = Objects.requireNonNullElse(query, "");

        if (term.length() > 200) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "关键词过长");
        }

        return new PageVO<>(
                datasets.list(project, term, size, ((long) page - 1) * size),
                datasets.count(project, term),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetVersionVO> versions(
            String project,
            String dataset,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        requiredDataset(project, dataset);

        return new PageVO<>(
                datasets.versions(project, dataset, size, ((long) page - 1) * size),
                datasets.versionCount(project, dataset),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetSampleVO> samples(
            String project,
            String dataset,
            String version,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        var snapshot = requiredVersion(project, dataset, version, false);
        var locations = datasets.samples(project, version, size, ((long) page - 1) * size);
        var values = new ArrayList<DatasetSampleVO>();
        for (var index :
                locations.stream().map(sample -> sample.getShardIndex()).distinct().toList()) {
            var shard =
                    datasets.shards(project, version).stream()
                            .filter(value -> value.getIndex() == index)
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new HubException(
                                                    ErrorCode.SERVICE_UNAVAILABLE, "样本分片定位缺失"));
            Path path = null;

            try {
                path = Files.createTempFile("hub-preview-", ".parquet");
                store.download(
                        shard.getObjectKey(), shard.getObjectVersionId(), path, 128L * 1024 * 1024);
                values.addAll(
                        files.preview(
                                path,
                                locations.stream()
                                        .filter(sample -> sample.getShardIndex() == index)
                                        .map(sample -> sample.getRowIndex())
                                        .toList()));
            } catch (IOException exception) {
                throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "样本预览暂不可用");
            } finally {
                if (path != null) {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException exception) {
                        // 临时文件使用随机名称，不把内容或路径写入日志。
                    }
                }
            }
        }
        var positions = new HashMap<String, Long>();
        locations.forEach(location -> positions.put(location.getSampleId(), location.getOrdinal()));
        values.sort(Comparator.comparingLong(value -> positions.get(value.getId())));

        return new PageVO<>(values, snapshot.getView().getSampleCount(), page, size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVersionVO review(
            String project,
            String dataset,
            String version,
            DatasetReviewRequest request) {
        access.require(project, Permission.PROJECT_MANAGE, true);
        var snapshot = requiredVersion(project, dataset, version, true);
        requireComplete(snapshot);

        if (!snapshot.getView().getStatus().equals("DRAFT")) {
            throw conflict("已发布版本的审核记录不可修改");
        }
        datasets.review(project, version, accounts.current().getId(), request);
        projects.audit(project, accounts.current().getId(), "DATASET_MANUALLY_REVIEWED", version);

        return requiredVersion(project, dataset, version, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVersionVO publish(
            String project,
            String dataset,
            String version) {
        access.require(project, Permission.DATASET_WRITE, true);
        var snapshot = requiredVersion(project, dataset, version, true);
        var view = snapshot.getView();

        if (view.getStatus().equals("PUBLISHED")) {
            return view;
        }
        requireComplete(snapshot);

        if (!view.getPrivacyStatus().equals("PASSED")
                || !view.getLeakageStatus().equals("PASSED")) {
            throw conflict("隐私与防泄漏人工复核均通过后才能发布");
        }
        if (view.getSampleCount()
                        != view.getSplits().values().stream().mapToLong(Long::longValue).sum()
                || snapshot.getStorageUri() == null
                || !snapshot.getStorageUri().startsWith("s3://")) {
            throw conflict("版本元数据不完整");
        }

        var hash = fingerprint.calculate(project, version);

        if (!hash.equals(view.getContentHash())) {
            throw conflict("导入后的版本目录与内容指纹不一致");
        }
        store.requirePrivateVersionedBucket();
        datasets.publish(project, version, hash);
        datasets.touch(project, dataset);
        projects.audit(project, accounts.current().getId(), "DATASET_VERSION_PUBLISHED", version);

        return requiredVersion(project, dataset, version, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public DatasetDiffVO diff(
            String project,
            String dataset,
            String from,
            String to) {
        access.require(project, Permission.PROJECT_READ);
        requireComplete(requiredVersion(project, dataset, from, false));
        requireComplete(requiredVersion(project, dataset, to, false));

        return datasets.diff(project, from, to);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public List<DatasetRefVO> refs(String project, String dataset) {
        access.require(project, Permission.PROJECT_READ);
        requiredDataset(project, dataset);

        return datasets.refs(project, dataset);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetRefVO ref(
            String project,
            String dataset,
            String kind,
            DatasetRefRequest request) {
        access.require(project, Permission.DATASET_WRITE, true);

        if (!List.of("BRANCH", "TAG").contains(kind)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "引用类型不合法");
        }

        var target = requiredVersion(project, dataset, request.getVersionId(), false);

        if (!target.getView().getStatus().equals("PUBLISHED")) {
            throw conflict("引用只能指向本数据集已发布版本");
        }

        var existing =
                datasets.refs(project, dataset).stream()
                        .filter(
                                value ->
                                        value.getKind().equals(kind)
                                                && value.getName().equals(request.getName()))
                        .findFirst();

        if (existing.isPresent()) {
            if (existing.get().getVersionId().equals(request.getVersionId())) {
                return existing.get();
            }
            if (kind.equals("TAG")
                    || !Objects.equals(
                            existing.get().getVersionId(), request.getExpectedVersionId())) {
                throw conflict("标签不能改指向，移动分支必须匹配原版本");
            }
        } else if (request.getExpectedVersionId() != null) {
            throw conflict("引用不存在或已经改变");
        }
        datasets.ref(
                project,
                dataset,
                kind,
                request.getName(),
                request.getVersionId(),
                existing.isPresent());
        projects.audit(
                project,
                accounts.current().getId(),
                "DATASET_" + kind + "_BOUND",
                target.getView().getId());

        return new DatasetRefVO(request.getName(), kind, request.getVersionId());
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public void rejectMutation(
            String project,
            String dataset,
            String version) {
        access.require(project, Permission.DATASET_WRITE);
        requiredVersion(project, dataset, version, false);
        throw conflict("版本样本不能原地覆盖或删除，请通过导入生成新版本");
    }

    /**
     * 校验真实导入完成，不接受其他任务或半成品作为版本。
     *
     * @param snapshot 当前版本。
     */
    private void requireComplete(DatasetVersionRow snapshot) {
        if (!snapshot.getView().isImportComplete()
                || snapshot.getView().getSampleCount() == 0
                || snapshot.getImportTaskId() == null
                || tasks.find(snapshot.getProjectId(), snapshot.getImportTaskId(), false)
                        .filter(task -> task.getView().getStatus() == TaskStatus.SUCCEEDED)
                        .isEmpty()) {
            throw conflict("版本导入尚未完整成功");
        }
    }

    /**
     * 绑定项目的数据集查找。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 真实资产。
     */
    private DatasetVO requiredDataset(String project, String dataset) {
        return datasets.find(project, dataset)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集不存在"));
    }

    /**
     * 绑定项目、数据集与版本的查找。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param lock 是否锁定。
     * @return 真实版本。
     */
    private DatasetVersionRow requiredVersion(
            String project,
            String dataset,
            String version,
            boolean lock) {
        return datasets.version(project, dataset, version, lock)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集版本不存在"));
    }

    /**
     * 创建安全的状态冲突。
     *
     * @param message 安全说明。
     * @return 领域错误。
     */
    private HubException conflict(String message) {
        return new HubException(ErrorCode.CONFLICT, message);
    }
}
