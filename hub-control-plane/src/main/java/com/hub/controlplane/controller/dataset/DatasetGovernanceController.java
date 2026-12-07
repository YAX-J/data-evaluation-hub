package com.hub.controlplane.controller.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.service.dataset.DatasetGovernanceService;
import com.hub.controlplane.service.dataset.LeakageScanService;
import com.hub.core.dto.dataset.SharingDecisionRequest;
import com.hub.core.dto.dataset.SharingRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.LeakageMatchVO;
import com.hub.core.vo.dataset.LineageGraphVO;
import com.hub.core.vo.dataset.SharingRequestVO;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 项目内自动防泄漏、完整血缘和真实共享审批入口。 */
@RestController
@Profile("middleware")
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/datasets/{datasetId}")
public class DatasetGovernanceController {

    /** 实际扫描能力。 */
    private final LeakageScanService scans;

    /** 明确输出未扫描时的 JSON null。 */
    private final ObjectMapper json;

    /** 授权图谱和审批。 */
    private final DatasetGovernanceService governance;

    /**
     * 提交真实异步扫描。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 候选版本。
     * @param key 幂等键。
     * @return 实际任务。
     */
    @PostMapping("/versions/{versionId}/leakage-scans")
    public TaskRunVO scan(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @RequestHeader("Idempotency-Key") String key) {
        return scans.submit(projectId, datasetId, versionId, key);
    }

    /**
     * 获取最近真实扫描，无扫描时返回 JSON null。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @return 实际报告或 null。
     */
    @GetMapping("/versions/{versionId}/leakage-scans")
    public JsonNode report(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId) {
        return json.valueToTree(scans.latest(projectId, datasetId, versionId));
    }

    /**
     * 疑似样本标识分页，不返回训练正文。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @param taskId 扫描任务。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 完整分页。
     */
    @GetMapping("/versions/{versionId}/leakage-scans/{taskId}/matches")
    public PageVO<LeakageMatchVO> matches(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @PathVariable String taskId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return scans.matches(projectId, datasetId, versionId, taskId, page, pageSize);
    }

    /**
     * 获取指定版本或数据集完整上下游血缘。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 可选根版本。
     * @param direction 查询方向。
     * @return 完整图谱。
     */
    @GetMapping("/lineage")
    public LineageGraphVO lineage(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @RequestParam(required = false) String versionId,
            @RequestParam(defaultValue = "BOTH") String direction) {
        return governance.lineage(projectId, datasetId, versionId, direction);
    }

    /**
     * 提交明确版本的共享审批。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param key 幂等键。
     * @param body 真实申请。
     * @return 实际申请。
     */
    @PostMapping("/sharing-requests")
    public SharingRequestVO request(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody SharingRequest body) {
        return governance.request(projectId, datasetId, key, body);
    }

    /**
     * 查询真实审批记录。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @return 申请列表。
     */
    @GetMapping("/sharing-requests")
    public List<SharingRequestVO> requests(
            @PathVariable String projectId,
            @PathVariable String datasetId) {
        return governance.requests(projectId, datasetId);
    }

    /**
     * 管理员作出共享审批决定。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param id 申请。
     * @param body 审批依据。
     * @return 实际审批终态。
     */
    @PostMapping("/sharing-requests/{id}/decision")
    public SharingRequestVO decide(
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String id,
            @Valid @RequestBody SharingDecisionRequest body) {
        return governance.decide(projectId, datasetId, id, body);
    }

    /**
     * 撤回数据集共享。
     *
     * @param projectId 源项目。
     * @param datasetId 数据集。
     */
    @PostMapping("/sharing/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable String projectId, @PathVariable String datasetId) {
        governance.revoke(projectId, datasetId);
    }
}
