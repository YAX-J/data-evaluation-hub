package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.report.EvalFeedbackTransfer;
import com.hub.core.dto.report.FeedbackLookupRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.report.FeedbackProgressVO;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 按真实项目权限读取不可变评测数据，并通过普通导入流程生成回流版本。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class EvaluationFeedbackService {

    /** 同项目资源授权。 */
    private final ProjectAccessService access;

    /** 稳定用户标识。 */
    private final AccountService accounts;

    /** 本服务拥有的数据版本目录。 */
    private final DatasetMapper datasets;

    /** 本服务拥有的任务目录。 */
    private final TaskMapper tasks;

    /** 按真实位置读取私有数据。 */
    private final DatasetSampleReader reader;

    /** 规范化导入文件。 */
    private final DatasetSampleConverter converter;

    /** 真实异步导入。 */
    private final DatasetImportService importer;

    /**
     * 为难例预览读取同项目已发布的评测输入。
     *
     * @param project 项目。
     * @param request 版本和有界样本标识。
     * @return 原始数据目录中的样本。
     */
    public List<DatasetSampleVO> sourceSamples(String project, EvalSourceSamplesRequest request) {
        access.require(project, Permission.PROJECT_READ);
        source(project, request.getDatasetId(), request.getVersionId());
        return read(project, request.getVersionId(), request.getSampleIds());
    }

    /**
     * 在项目内按回流来源读取实际状态，不依赖评测侧是否已接收到创建响应。
     *
     * @param project 当前项目。
     * @param request 评测标识和当前页样本。
     * @return 每个已回流样本的最新状态。
     */
    public List<FeedbackProgressVO> progress(String project, FeedbackLookupRequest request) {
        access.require(project, Permission.PROJECT_READ);
        return datasets.feedbackProgress(project, request.getEvalTaskId(), request.getSamples());
    }

    /**
     * 复制真实来源样本，保留原始分区与隐私治理流程。
     *
     * @param project 项目。
     * @param key 用户请求幂等键。
     * @param request 来源及安全归因标签。
     * @return 已创建的真实版本草稿。
     */
    public DatasetVersionVO feedback(String project, String key, EvalFeedbackTransfer request) {
        access.require(project, Permission.DATASET_WRITE);
        if (key.isBlank() || key.length() > 128) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "需要有效的回流幂等键");
        }
        var source = source(project, request.getSourceDatasetId(), request.getSourceVersionId());
        var target = DatasetConverter.view(datasets.find(project, request.getTargetDatasetId()))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "回流目标数据集不存在"));
        if (source.getModality() != target.getModality()) {
            throw new HubException(ErrorCode.CONFLICT, "回流目标和源数据集的模态必须相同");
        }
        var ids = request.getTagsBySample().keySet().stream().sorted().toList();
        var samples = read(project, request.getSourceVersionId(), ids);
        if (samples.size() != ids.size()) {
            throw new HubException(ErrorCode.CONFLICT, "存在不属于固定评测版本的回流样本");
        }

        var content = new ByteArrayOutputStream();
        for (var sample : samples) {
            var tags = new LinkedHashSet<>(sample.getTags());
            request.getTagsBySample().get(sample.getId()).stream().sorted()
                    .forEach(tag -> tags.add("badcase:" + tag));
            tags.add("eval-task:" + request.getEvalTaskId());
            var value = Map.of("sampleId", sample.getId(), "split", sample.getSplit(), "tags", tags,
                    "payload", sample.getPayload());
            byte[] line = converter.encode(value).getBytes(StandardCharsets.UTF_8);
            if ((long) content.size() + line.length + 1 > 40L * 1024 * 1024) {
                throw new HubException(ErrorCode.INVALID_PAYLOAD, "本次回流样本总大小超过四十 MiB");
            }
            content.writeBytes(line);
            content.write('\n');
        }
        String subject = accounts.current().getId();
        String versionName = "hardcases-" + TaskRules.digest(TaskRules.json(List.of(project, subject, key)))
                .substring(0, 32);
        var options = new DatasetImportRequest(versionName, samples.getFirst().getSplit(), null, null);
        var task = importer.uploadFeedback(project, "eval-feedback:" + TaskRules.digest(key),
                options, content.toByteArray(), request);
        var stored = TaskConverter.row(tasks.find(project, task.getId(), false)).orElseThrow();
        return DatasetConverter.row(datasets.version(project, target.getId(),
                (String) stored.getPayload().get("versionId"), false)).orElseThrow().getView();
    }

    /**
     * 验证来源版本属于项目且为 EVAL/GOLD 发布快照。
     *
     * @param project 项目。
     * @param dataset 来源数据集。
     * @param version 固定版本。
     * @return 来源快照。
     */
    private DatasetVersionRow source(String project, String dataset, String version) {
        var row = DatasetConverter.row(datasets.version(project, dataset, version, false))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "评测来源版本不存在"));
        var published = row.getView();
        if (!Objects.equals(published.getStatus(), "PUBLISHED")
                || published.getSplits().getOrDefault("TRAIN", 0L) > 0) {
            throw new HubException(ErrorCode.CONFLICT, "仅允许读取已发布的 EVAL/GOLD 评测数据");
        }
        return row;
    }

    /**
     * 读取真实样本并防止触碰训练分区。
     *
     * @param project 项目。
     * @param version 版本。
     * @param ids 选择的标识。
     * @return 实际样本。
     */
    private List<DatasetSampleVO> read(String project, String version, List<String> ids) {
        var samples = reader.readById(project, version, ids.stream().distinct().toList());
        if (samples.stream().anyMatch(sample -> sample.getSplit() != DataSplit.EVAL && sample.getSplit() != DataSplit.GOLD)) {
            throw new HubException(ErrorCode.CONFLICT, "评测来源存在不允许的样本分区");
        }
        return samples;
    }
}
