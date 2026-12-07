package com.hub.controlplane.controller.dataset;

import com.hub.controlplane.service.dataset.DatasetGovernanceService;
import com.hub.core.dto.dataset.DatasetReferenceRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetReferenceVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.SharedDatasetVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 目标项目的共享目录与只读引用入口，原项目通用接口仍要求源项目权限。 */
@RestController
@Profile("middleware")
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class DatasetSharingController {

    /** 源审批与目标项目独立授权。 */
    private final DatasetGovernanceService governance;

    /**
     * 查询已批准版本的组织目录。
     *
     * @param projectId 当前项目。
     * @param query 名称关键词。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 共享目录页。
     */
    @GetMapping("/shared-datasets")
    public PageVO<SharedDatasetVO> catalog(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return governance.catalog(projectId, query, page, pageSize);
    }

    /**
     * 创建固定版本只读引用。
     *
     * @param projectId 目标项目。
     * @param key 幂等键。
     * @param body 明确源版本。
     * @return 目标引用。
     */
    @PostMapping("/dataset-references")
    public DatasetReferenceVO reference(
            @PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody DatasetReferenceRequest body) {
        return governance.reference(projectId, key, body);
    }

    /**
     * 查询目标项目引用分页。
     *
     * @param projectId 目标项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 实际引用页。
     */
    @GetMapping("/dataset-references")
    public PageVO<DatasetReferenceVO> references(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return governance.references(projectId, page, pageSize);
    }

    /**
     * 每次检查审批后读取只读源元数据。
     *
     * @param projectId 目标项目。
     * @param id 引用。
     * @return 安全源快照。
     */
    @GetMapping("/dataset-references/{id}")
    public SharedDatasetVO get(@PathVariable String projectId, @PathVariable String id) {
        return governance.referenced(projectId, id);
    }

    /**
     * 只读预览已批准固定版本。
     *
     * @param projectId 目标项目。
     * @param id 引用。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 实际批准样本页。
     */
    @GetMapping("/dataset-references/{id}/samples")
    public PageVO<DatasetSampleVO> samples(
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int pageSize) {
        return governance.referencedSamples(projectId, id, page, pageSize);
    }
}
