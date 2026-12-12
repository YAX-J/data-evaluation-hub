package com.hub.controlplane.service.dataset;

import com.hub.core.bo.task.TaskRow;
import com.hub.core.dto.dataset.DatasetReferenceRequest;
import com.hub.core.dto.dataset.SharingDecisionRequest;
import com.hub.core.dto.dataset.SharingRequest;
import com.hub.core.enums.Permission;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetReferenceVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.dataset.LineageGraphVO;
import com.hub.core.vo.dataset.SharedDatasetVO;
import com.hub.core.vo.dataset.SharingRequestVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** 完整血缘与受控跨项目共享能力，引用不授予源资产写权限。 */
public interface DatasetGovernanceService {

    /**
     * 查询本项目完整上下游血缘。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 可选根版本。
     * @param direction 遍历方向。
     * @return 完整图谱。
     */
    LineageGraphVO lineage(
            @NotBlank String project,
            @NotBlank String dataset,
            String version,
            @NotBlank String direction);

    /**
     * 对明确已发布、隐私通过的版本提出共享申请。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param key 幂等键。
     * @param request 共享依据与目标。
     * @return 持久化申请。
     */
    SharingRequestVO request(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String key,
            @NotNull @Valid SharingRequest request);

    /**
     * 查看数据集的真实审批记录。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 记录清单。
     */
    List<SharingRequestVO> requests(@NotBlank String project, @NotBlank String dataset);

    /**
     * 管理员审批固定申请。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param id 申请标识。
     * @param decision 审批决定。
     * @return 实际终态申请。
     */
    SharingRequestVO decide(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String id,
            @NotNull @Valid SharingDecisionRequest decision);

    /**
     * 撤回共享并立即停止既有引用的正文读取。
     *
     * @param project 源项目。
     * @param dataset 源数据集。
     */
    void revoke(@NotBlank String project, @NotBlank String dataset);

    /**
     * 在当前项目权限内浏览组织共享目录。
     *
     * @param project 目标项目。
     * @param query 名称检索。
     * @param page 页码。
     * @param size 页大小。
     * @return 只包含批准版本的目录。
     */
    PageVO<SharedDatasetVO> catalog(
            @NotBlank String project,
            String query,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 在目标项目创建只读版本引用。
     *
     * @param project 目标项目。
     * @param key 幂等键。
     * @param request 明确源版本。
     * @return 真实引用。
     */
    DatasetReferenceVO reference(
            @NotBlank String project,
            @NotBlank String key,
            @NotNull @Valid DatasetReferenceRequest request);

    /**
     * 查询目标项目引用分页。
     *
     * @param project 目标项目。
     * @param page 页码。
     * @param size 页大小。
     * @return 引用分页。
     */
    PageVO<DatasetReferenceVO> references(
            @NotBlank String project,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 每次重新验证源审批，返回安全的固定快照元数据。
     *
     * @param project 目标项目。
     * @param id 目标引用。
     * @return 批准快照。
     */
    SharedDatasetVO referenced(@NotBlank String project, @NotBlank String id);

    /**
     * 通过目标项目只读引用读取已批准版本的有界样本页。
     *
     * @param project 目标项目。
     * @param id 引用。
     * @param page 页码。
     * @param size 页大小。
     * @return 授权样本页。
     */
    PageVO<DatasetSampleVO> referencedSamples(
            @NotBlank String project,
            @NotBlank String id,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 正式套件和门禁绑定前重新核对纯评测分区及发布审核状态。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param permission EVAL_WRITE 或 GATE_WRITE。
     * @return 允许绑定的只读版本。
     */
    DatasetVersionVO evaluationReference(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version,
            @NotNull Permission permission);

    /**
     * 仅供已认证评测服务核对不可变任务中绑定的数据和当前训练基线。
     *
     * @param project 当前项目。
     * @param task 内部按项目读取的推理任务。
     */
    void verifyGateDataset(@NotBlank String project, @NotNull TaskRow task);
}
