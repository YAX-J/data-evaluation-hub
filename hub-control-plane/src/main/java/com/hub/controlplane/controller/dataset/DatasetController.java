package com.hub.controlplane.controller.dataset;

import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.service.dataset.DatasetImportService;
import com.hub.controlplane.service.dataset.DatasetService;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.dataset.DatasetRefRequest;
import com.hub.core.dto.dataset.DatasetReviewRequest;
import com.hub.core.dto.dataset.DatasetWriteRequest;
import com.hub.core.dto.dataset.HistoricalPrivacyAttestationRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetDiffVO;
import com.hub.core.vo.dataset.DatasetRefVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 项目内真实数据集接口，身份、归属和发布规则继续由服务层核对。 */
@RestController
@Profile("middleware")
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/datasets")
public class DatasetController {

    /** 数据集元数据与版本能力。 */
    private final DatasetService datasets;

    /** 真实异步导入能力。 */
    private final DatasetImportService imports;

    /** 有界字段映射声明恢复。 */
    private final DatasetSampleConverter converter;

    /**
     * 创建默认私有资产。
     *
     * @param projectId 项目。
     * @param body 元数据。
     * @return 真实资产。
     */
    @PostMapping
    public DatasetVO create(
            @PathVariable String projectId,
            @Valid @RequestBody DatasetWriteRequest body) {
        return datasets.create(projectId, body);
    }

    /**
     * 按名称分页查询。
     *
     * @param projectId 项目。
     * @param query 关键词。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 项目资产页。
     */
    @GetMapping
    public PageVO<DatasetVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return datasets.list(projectId, query, page, pageSize);
    }

    /**
     * 查询指定资产。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @return 元数据。
     */
    @GetMapping("/{datasetId}")
    public DatasetVO get(@PathVariable String projectId, @PathVariable String datasetId) {
        return datasets.get(projectId, datasetId);
    }

    /**
     * 查询真实版本分页。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 版本页。
     */
    @GetMapping("/{datasetId}/versions")
    public PageVO<DatasetVersionVO> versions(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return datasets.versions(projectId, datasetId, page, pageSize);
    }

    /**
     * 读取项目内的指定版本元数据。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @return 版本视图。
     */
    @GetMapping("/{datasetId}/versions/{versionId}")
    public DatasetVersionVO version(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId) {
        return datasets.version(projectId, datasetId, versionId);
    }

    /**
     * 上传有界文件并创建真实任务。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param key 幂等键。
     * @param file 实际文件。
     * @param version 新版本名称。
     * @param split 默认分区。
     * @param parentVersionId 可选的已发布父版本。
     * @param contract 可选 JSON 字段映射。
     * @return 持久化导入任务。
     */
    @PostMapping(value = "/{datasetId}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public TaskRunVO upload(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @RequestHeader("Idempotency-Key") String key,
            @RequestPart("file") MultipartFile file,
            @RequestParam String version,
            @RequestParam DataSplit split,
            @RequestParam(required = false) String parentVersionId,
            @RequestParam(required = false) String contract) {
        return imports.upload(
                projectId,
                datasetId,
                key,
                new DatasetImportRequest(
                        version, split, parentVersionId, converter.contract(contract)),
                file);
    }

    /**
     * 查询当前数据集的导入状态。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param taskId 导入任务。
     * @return 真实状态。
     */
    @GetMapping("/{datasetId}/imports/{taskId}")
    public TaskRunVO importStatus(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String taskId) {
        return imports.status(projectId, datasetId, taskId);
    }

    /**
     * 请求取消真实导入。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param taskId 导入任务。
     * @return 实际取消状态。
     */
    @PostMapping("/{datasetId}/imports/{taskId}/cancel")
    public TaskRunVO cancelImport(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String taskId) {
        return imports.cancel(projectId, datasetId, taskId);
    }

    /**
     * 查询真实样本分页。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 私有样本页。
     */
    @GetMapping("/{datasetId}/versions/{versionId}/samples")
    public PageVO<DatasetSampleVO> samples(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int pageSize) {
        return datasets.samples(projectId, datasetId, versionId, page, pageSize);
    }

    /**
     * 记录真实人工隐私与防泄漏复核。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @param body 复核依据与结论。
     * @return 复核后的版本。
     */
    @PostMapping("/{datasetId}/versions/{versionId}/review")
    public DatasetVersionVO review(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @Valid @RequestBody DatasetReviewRequest body) {
        return datasets.review(projectId, datasetId, versionId, body);
    }

    /**
     * 为升级前发布且缺少证据的快照补录历史隐私确认。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 历史发布版本。
     * @param body 明确的人工确认与依据。
     * @return 带独立证据的版本视图。
     */
    @PostMapping("/{datasetId}/versions/{versionId}/privacy-attestation")
    public DatasetVersionVO attestHistoricalPrivacy(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @Valid @RequestBody HistoricalPrivacyAttestationRequest body) {
        return datasets.attestHistoricalPrivacy(projectId, datasetId, versionId, body);
    }

    /**
     * 发布已审核的不可变版本。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @return 已发布版本。
     */
    @PostMapping("/{datasetId}/versions/{versionId}/publish")
    public DatasetVersionVO publish(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId) {
        return datasets.publish(projectId, datasetId, versionId);
    }

    /**
     * 比较两个完整版本的全部样本目录。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param fromVersionId 旧版本。
     * @param toVersionId 新版本。
     * @return 完整差异计数。
     */
    @GetMapping("/{datasetId}/versions/diff")
    public DatasetDiffVO diff(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @RequestParam String fromVersionId,
            @RequestParam String toVersionId) {
        return datasets.diff(projectId, datasetId, fromVersionId, toVersionId);
    }

    /**
     * 查询实际分支与标签。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @return 引用清单。
     */
    @GetMapping("/{datasetId}/refs")
    public List<DatasetRefVO> refs(@PathVariable String projectId, @PathVariable String datasetId) {
        return datasets.refs(projectId, datasetId);
    }

    /**
     * 创建不可变标签或以旧目标为条件移动分支。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param kind BRANCH 或 TAG。
     * @param body 引用请求。
     * @return 实际引用。
     */
    @PostMapping("/{datasetId}/refs/{kind}")
    public DatasetRefVO ref(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String kind,
            @Valid @RequestBody DatasetRefRequest body) {
        return datasets.ref(projectId, datasetId, kind, body);
    }

    /**
     * 拒绝绕过版本流程直接修改或删除快照。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     */
    @RequestMapping(
            value = {
                "/{datasetId}/versions/{versionId}",
                "/{datasetId}/versions/{versionId}/samples/{sampleId}"
            },
            method = {RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE})
    public void rejectMutation(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId) {
        datasets.rejectMutation(projectId, datasetId, versionId);
    }
}
