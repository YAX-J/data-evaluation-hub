package com.hub.controlplane.service.project;

import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.dto.project.QuotaWriteRequest;
import com.hub.core.vo.project.QuotaReservationVO;
import com.hub.core.vo.project.QuotaVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** 项目配额查询、配置和任务提交前的幂等预占，不代替真实任务执行。 */
public interface QuotaService {

    /**
     * 仅根据已终止且绑定预占的真实任务结算，供控制面异步执行使用，不对外暴露任意主体结算。
     *
     * @param projectId 项目标识。
     * @param taskId 终止任务标识。
     * @return 已结算预占。
     */
    QuotaReservationVO settleCompletedTask(@NotBlank String projectId, @NotBlank String taskId);

    /**
     * 查询真实配额账本。
     *
     * @param projectId 项目标识。
     * @return 配额与用量。
     */
    QuotaVO get(@NotBlank String projectId);

    /**
     * 管理员配置上限，不得低于已用及预占量。
     *
     * @param projectId 项目标识。
     * @param request 新上限。
     * @return 更新后账本。
     */
    QuotaVO update(@NotBlank String projectId, @NotNull @Valid QuotaWriteRequest request);

    /**
     * 任务提交前预占；同键同内容重放，同键不同内容冲突。
     *
     * @param projectId 项目标识。
     * @param request 预算上界。
     * @return 预占结果。
     */
    QuotaReservationVO reserve(
            @NotBlank String projectId,
            @NotNull @Valid QuotaReservationRequest request);

    /**
     * 结算本主体申请，实际消耗不得大于预占；重复结算必须内容一致。
     *
     * @param projectId 项目标识。
     * @param reservationId 预占标识。
     * @param request 实际用量。
     * @return 已结算预占。
     */
    QuotaReservationVO settle(
            @NotBlank String projectId,
            @NotBlank String reservationId,
            @NotNull @Valid QuotaSettlementRequest request);
}
