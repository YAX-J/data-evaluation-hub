package com.hub.controlplane.service.task;

import com.hub.controlplane.service.auth.InternalCaller;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/** 当前控制面的持久化任务能力，内部 Worker 协议与公开读写分开授权。 */
public interface TaskService {

    /**
     * 授权、预占并按提交键幂等入队。
     *
     * @param project 项目。
     * @param key 幂等键。
     * @param request 任务输入。
     * @return 真实持久化状态。
     */
    TaskRunVO submit(
            @NotBlank String project,
            @NotBlank String key,
            @NotNull @Valid TaskSubmitRequest request);

    /**
     * 查询项目内任务。
     *
     * @param project 项目。
     * @param id 任务。
     * @return 不含租约的状态。
     */
    TaskRunVO get(@NotBlank String project, @NotBlank String id);

    /**
     * 分页查询项目任务。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @return 真实任务分页。
     */
    PageVO<TaskRunVO> list(
            @NotBlank String project,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 执行取消、暂停或恢复，运行中取消等待 Worker 确认。
     *
     * @param project 项目。
     * @param id 任务。
     * @param action cancel、pause 或 resume。
     * @return 更新后的状态。
     */
    TaskRunVO command(
            @NotBlank String project,
            @NotBlank String id,
            @NotBlank String action);

    /**
     * 为已认证的内部 Worker 优先领取可运行任务。
     *
     * @param request Worker 能力声明。
     * @return 当前领取，没有任务时返回 null。
     */
    TaskLeaseVO claim(@NotNull @Valid TaskClaimRequest request);

    /**
     * 按已经验证的服务身份限制远程 Worker 的队列范围。
     *
     * @param caller 已认证的执行服务。
     * @param request Worker 能力声明。
     * @return 受限队列中的任务租约，没有候选时为空。
     */
    TaskLeaseVO claim(@NotNull InternalCaller caller, @NotNull @Valid TaskClaimRequest request);

    /**
     * 验证租约后持久化心跳、断点及累计用量。
     *
     * @param project 项目。
     * @param id 任务。
     * @param request 受租约保护的观测。
     * @return 更新状态。
     */
    TaskRunVO update(
            @NotBlank String project,
            @NotBlank String id,
            @NotNull @Valid TaskUpdateRequest request);

    /**
     * 核对持久化任务归属与租约后，保存远程 Worker 的任务观测。
     *
     * @param caller 已认证的执行服务。
     * @param project 项目。
     * @param id 任务。
     * @param request 受租约保护的观测。
     * @return 更新后的状态。
     */
    TaskRunVO update(
            @NotNull InternalCaller caller,
            @NotBlank String project,
            @NotBlank String id,
            @NotNull @Valid TaskUpdateRequest request);

    /**
     * 在调用方已有事务中锁定并验证租约，供导入结果写入使用。
     *
     * @param project 项目。
     * @param id 任务。
     * @param token 当前领取凭证。
     * @return 受锁保护的任务。
     */
    TaskRow requireLease(
            String project,
            String id,
            String token);

    /**
     * 原子绑定导入产物并结束任务，只供控制面实际导入器调用。
     *
     * @param project 项目。
     * @param id 任务。
     * @param token 当前租约。
     * @param versionId 实际生成的版本。
     * @param storage 实际存储。
     * @param checkpoint 完成断点。
     * @return 已完成任务。
     */
    TaskRunVO completeImport(
            String project,
            String id,
            String token,
            String versionId,
            long storage,
            Map<String, Object> checkpoint);

    /**
     * 仅供真实扫描事务在报告冻结后原子结束任务，不对外暴露成功回报。
     *
     * @param project 项目。
     * @param id 扫描任务。
     * @param token 当前租约。
     * @return 实际终态。
     */
    TaskRunVO completeLeakage(
            String project,
            String id,
            String token);
}
