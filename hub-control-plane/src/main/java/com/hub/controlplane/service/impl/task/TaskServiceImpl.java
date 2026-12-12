package com.hub.controlplane.service.impl.task;

import com.hub.controlplane.config.TaskExecutionProperties;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.converter.project.ProjectConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.auth.InternalCaller;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.project.QuotaService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 持久化任务状态机，行锁、租约隔离和配额结算均在本服务事务内完成。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class TaskServiceImpl implements TaskService {

    /** 任务持久化。 */
    private final TaskMapper tasks;

    /** 同步请求授权。 */
    private final ProjectAccessService access;

    /** 当前提交者。 */
    private final AccountService accounts;

    /** 异步执行时重新核对成员和项目。 */
    private final ProjectMapper projects;

    /** 异步执行时重新核对账号启用状态。 */
    private final UserAccountMapper users;

    /** 真实预占与结算。 */
    private final QuotaService quotas;

    /** 可测试的时钟。 */
    private final Clock clock;

    /** 租约与轮询参数。 */
    private final TaskExecutionProperties configuration;

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO submit(
            String project,
            String key,
            TaskSubmitRequest request) {
        if (key.length() > 128) {
            throw invalid();
        }
        access.require(project, TaskRules.permission(request.getType()), true);
        var subject = accounts.current().getId();
        var hash = submissionHash(request);
        var prior = TaskConverter.row(tasks.byKey(project, subject, key));

        if (prior.isPresent()) {
            if (!prior.get().getRequestHash().equals(hash)) {
                throw conflict("同一提交键的任务内容不一致");
            }
            return prior.get().getView();
        }

        var id = UUID.randomUUID().toString();
        var reservation =
                quotas.reserve(
                        project,
                        new QuotaReservationRequest(
                                "task:" + id,
                                request.getStorageBytes(),
                                request.getTokens(),
                                TaskRules.permission(request.getType())));
        var view =
                TaskRunVO.builder()
                        .id(id)
                        .name(request.getName())
                        .type(request.getType())
                        .status(TaskStatus.QUEUED)
                        .priority(request.getType() == TaskType.GATE_EVALUATION ? 100 : 50)
                        .build();
        var value =
                TaskRow.builder()
                        .view(view)
                        .projectId(project)
                        .createdBy(subject)
                        .idempotencyKey(key)
                        .requestHash(hash)
                        .quotaReservationId(reservation.getId())
                        .payload(TaskRules.map(TaskRules.json(request.getPayload())))
                        .build();
        tasks.insert(value.getProjectId(), TaskConverter.entity(value));
        tasks.event(
                value.getProjectId(), UUID.randomUUID().toString(), TaskConverter.entity(value));
        projects.audit(project, UUID.randomUUID().toString(), subject, "TASK_SUBMITTED", id);

        return required(project, id, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public TaskRunVO get(String project, String id) {
        access.require(project, Permission.PROJECT_READ);
        return required(project, id, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<TaskRunVO> list(
            String project,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        return new PageVO<>(
                TaskConverter.views(tasks.list(project, size, ((long) page - 1) * size)),
                tasks.count(project),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO command(
            String project,
            String id,
            String action) {
        access.require(project, Permission.PROJECT_READ, true);
        var value = required(project, id, true);
        access.require(project, TaskRules.permission(value.getView().getType()));
        var view = value.getView();

        if (action.equals("cancel")) {
            if (TaskRules.terminal(view.getStatus())) {
                return view;
            }
            if (view.isCancelRequested()) {
                return view;
            }
            view.setCancelRequested(true);

            if (view.getStatus() == TaskStatus.RUNNING) {
                tasks.save(value.getProjectId(), TaskConverter.entity(value));
                projects.audit(
                        project,
                        UUID.randomUUID().toString(),
                        accounts.current().getId(),
                        "TASK_CANCEL_REQUESTED",
                        id);

                return required(project, id, false).getView();
            }
            change(value, TaskStatus.CANCELLED);
        } else if (action.equals("pause")) {
            if (view.getStatus() == TaskStatus.RUNNING) {
                throw conflict("运行中的任务由 Worker 在断点处确认暂停");
            }
            if (view.getStatus() == TaskStatus.PAUSED) {
                return view;
            }
            change(value, TaskStatus.PAUSED);
        } else if (action.equals("resume")) {
            if (view.getStatus() != TaskStatus.PAUSED) {
                throw conflict("只能恢复暂停任务");
            }
            value.setLeaseHash(null);
            change(value, TaskStatus.QUEUED);
        } else {
            throw invalid();
        }
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "TASK_" + action.toUpperCase(Locale.ROOT),
                id);

        return required(project, id, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskLeaseVO claim(TaskClaimRequest request) {
        if (request.getTypes().stream().anyMatch(Objects::isNull)) {
            throw invalid();
        }

        return claimCandidate(request.getWorkerId(), request.getTypes(), request.getPayloadKind(), null);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskLeaseVO claim(InternalCaller caller, TaskClaimRequest request) {
        var kind = request.getPayloadKind();
        var types = request.getTypes().stream().distinct().filter(type -> owns(caller, type, kind)).toList();
        if (types.isEmpty() || !types.containsAll(request.getTypes())) {
            throw foreignTask();
        }

        return claimCandidate(request.getWorkerId(), types, kind, caller);
    }

    /**
     * 锁定受控候选并发放租约，远程领取同时核对持久化任务归属。
     *
     * @param workerId Worker 实例标识。
     * @param types 调用方可读取的任务类型。
     * @param kind 精确载荷协议。
     * @param caller 已认证的远程服务，本地 Worker 为空。
     * @return 新租约，没有可运行任务时为空。
     */
    private TaskLeaseVO claimCandidate(
            String workerId, List<TaskType> types, String kind, InternalCaller caller) {
        var candidate = TaskConverter.row(tasks.candidateForWorker(types, kind, caller != null));

        if (candidate.isEmpty()) {
            return null;
        }

        var value =
                required(candidate.get().getProjectId(), candidate.get().getView().getId(), true);
        requireOwner(caller, value);

        try {
            requireCreator(value);
        } catch (HubException exception) {
            value.getView().setError("AUTHORIZATION_REVOKED");
            change(value, TaskStatus.FAILED);

            return null;
        }
        if (value.getView().isCancelRequested()) {
            change(value, TaskStatus.CANCELLED);
            return null;
        }
        if (value.getView().getStatus() == TaskStatus.RUNNING) {
            change(value, TaskStatus.PENDING);
        }

        var token = UUID.randomUUID().toString() + UUID.randomUUID();
        value.setAttempt(value.getAttempt() + 1);
        value.setWorkerId(workerId);
        value.setLeaseHash(TaskRules.digest(token));
        value.setLeaseUntil(OffsetDateTime.now(clock).plusSeconds(configuration.getLeaseSeconds()));
        change(value, TaskStatus.RUNNING);

        return new TaskLeaseVO(
                required(value.getProjectId(), value.getView().getId(), false).getView(),
                value.getProjectId(),
                token,
                value.getPayload(),
                value.getAttempt());
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO update(
            String project,
            String id,
            TaskUpdateRequest request) {
        return updateObservation(null, project, id, request);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO update(InternalCaller caller, String project, String id, TaskUpdateRequest request) {
        return updateObservation(caller, project, id, request);
    }

    /**
     * 在同一行锁下检查任务归属与租约并持久化观测。
     *
     * @param caller 已认证的远程服务，本地 Worker 为空。
     * @param project 项目。
     * @param id 任务。
     * @param request 当前租约的累计观测。
     * @return 持久化任务状态。
     */
    private TaskRunVO updateObservation(
            InternalCaller caller, String project, String id, TaskUpdateRequest request) {
        ProjectConverter.row(projects.find(project, true))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "项目不存在"));
        var value = required(project, id, true);
        requireOwner(caller, value);
        verifyToken(value, request.getLeaseToken());

        if (TaskRules.terminal(value.getView().getStatus())) {
            var view = value.getView();

            if (view.getStatus() != request.getStatus()
                    || view.getStorageBytes() != request.getStorageBytes()
                    || view.getTokens() != request.getTokens()
                    || view.getCost().compareTo(request.getCost()) != 0
                    || view.getProgress() != request.getProgress()
                    || !Objects.equals(
                            view.getError(),
                            request.getStatus() == TaskStatus.FAILED
                                    ? Objects.requireNonNullElse(
                                            request.getError(), "WORKER_FAILED")
                                    : null)
                    || !TaskRules.json(view.getCheckpoint())
                            .equals(TaskRules.json(request.getCheckpoint()))) {
                throw conflict("任务终态重放内容不一致");
            }

            return view;
        }
        verifyActive(value);
        requireCreator(value);
        var view = value.getView();
        var status = request.getStatus();

        if (status == TaskStatus.SUCCEEDED
                && (request.getProgress() != 100
                        || (view.getType() == TaskType.DATASET_IMPORT
                                || view.getType() == TaskType.LEAKAGE_SCAN
                                || view.getType() == TaskType.PIPELINE))) {
            throw conflict("导入产物必须由实际导入事务提交，成功进度必须为一百");
        }
        if (status != TaskStatus.RUNNING
                && status != TaskStatus.PAUSED
                && !TaskRules.terminal(status)) {
            throw invalid();
        }
        if (request.getProgress() < view.getProgress()
                || request.getStorageBytes() < view.getStorageBytes()
                || request.getTokens() < view.getTokens()
                || request.getCost().compareTo(view.getCost()) < 0) {
            throw conflict("任务进度与累计用量不能回退");
        }
        if (view.isCancelRequested() && status == TaskStatus.SUCCEEDED) {
            throw conflict("已请求取消的任务不能提交成功");
        }
        // 只接受有限错误码和行号，杜绝 Worker 把上游异常正文存入公开视图。
        if (request.getError() != null
                && !request.getError().matches("[A-Z_]{1,80}(:line=[0-9]{1,12})?")) {
            throw invalid();
        }
        TaskRules.json(request.getCheckpoint());
        // 已发出的并发调用可能超支。仅真实推理可按实上报，不允许超额任务成功或暂停。
        boolean inference = view.getType() == TaskType.EVALUATION
                && "sut-inference-v1".equals(value.getPayload().get("kind"));
        long reserved = inference ? ((Number) value.getPayload().get("tokenBudget")).longValue() : request.getTokens();
        if (request.getTokens() > reserved) {
            if (status != TaskStatus.RUNNING && status != TaskStatus.FAILED && status != TaskStatus.CANCELLED) {
                throw conflict("超额推理必须失败或取消");
            }
            if (!tasks.withinBudget(project, value.getQuotaReservationId(), request.getStorageBytes(), reserved)) {
                throw conflict("推理预占不匹配");
            }
        } else {
            ensureBudget(value, request.getStorageBytes(), request.getTokens());
        }

        if (request.getCost().compareTo(new BigDecimal("99999999999999.999999")) > 0
                || request.getCost().scale() > 6) {
            throw invalid();
        }
        view.setProgress(status == TaskStatus.SUCCEEDED ? 100 : request.getProgress());
        view.setCheckpoint(TaskRules.map(TaskRules.json(request.getCheckpoint())));
        view.setStorageBytes(request.getStorageBytes());
        view.setTokens(request.getTokens());
        view.setCost(request.getCost());
        view.setError(
                status == TaskStatus.FAILED
                        ? Objects.requireNonNullElse(request.getError(), "WORKER_FAILED")
                        : null);
        value.setLeaseUntil(OffsetDateTime.now(clock).plusSeconds(configuration.getLeaseSeconds()));
        change(value, status);

        return required(project, id, false).getView();
    }

    /**
     * 以任务不可变的类型和载荷协议确定执行方。
     *
     * @param caller 认证服务。
     * @param type 持久化或请求的任务类型。
     * @param kind 持久化或请求的载荷协议。
     * @return 当前服务是否拥有该任务协议。
     */
    private boolean owns(InternalCaller caller, TaskType type, Object kind) {
        return switch (caller) {
            case PIPELINE -> type == TaskType.PIPELINE && kind == null;
            case EVAL_ENGINE -> (type == TaskType.EVALUATION
                            && (kind == null || "sut-inference-v1".equals(kind)))
                    || (type == TaskType.GATE_EVALUATION && kind == null);
        };
    }

    /**
     * 拒绝不属于当前服务的持久化任务，兼容从旧版本恢复的租约。
     *
     * @param caller 认证服务，本地可信调用为空。
     * @param task 已锁定任务。
     */
    private void requireOwner(InternalCaller caller, TaskRow task) {
        if (caller != null && !owns(caller, task.getView().getType(), task.getPayload().get("kind"))) {
            throw foreignTask();
        }
    }

    /**
     * 生成不回显任务载荷的执行方错误。
     *
     * @return 远程服务任务范围拒绝。
     */
    private HubException foreignTask() {
        return new HubException(ErrorCode.FORBIDDEN, "内部服务无权执行该任务协议");
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TaskRow requireLease(
            String project,
            String id,
            String token) {
        ProjectConverter.row(projects.find(project, true))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "项目不存在"));
        var value = required(project, id, true);
        verifyToken(value, token);
        verifyActive(value);
        requireCreator(value);

        if (value.getView().isCancelRequested()) {
            throw conflict("任务已请求取消");
        }

        return value;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO completeImport(
            String project,
            String id,
            String token,
            String versionId,
            long storage,
            Map<String, Object> checkpoint) {
        var value = requireLease(project, id, token);

        if ((value.getView().getType() != TaskType.DATASET_IMPORT
                        && value.getView().getType() != TaskType.PIPELINE)
                || !versionId.equals(value.getPayload().get("versionId"))) {
            throw conflict("任务产物绑定不一致");
        }
        value.getView().setOutputVersionId(versionId);
        ensureBudget(value, storage, value.getView().getTokens());
        value.getView().setStorageBytes(storage);
        value.getView().setCheckpoint(checkpoint);
        value.getView().setProgress(100);
        change(value, TaskStatus.SUCCEEDED);

        return required(project, id, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO completeLeakage(
            String project,
            String id,
            String token) {
        var value = requireLease(project, id, token);

        if (value.getView().getType() != TaskType.LEAKAGE_SCAN) {
            throw conflict("任务不是实际防泄漏扫描");
        }
        value.getView().setProgress(100);
        change(value, TaskStatus.SUCCEEDED);

        return required(project, id, false).getView();
    }

    /**
     * 验证任务创建者仍具备实际权限，不依赖过期会话或客户端身份头。
     *
     * @param value 当前任务。
     */
    private void requireCreator(TaskRow value) {
        var project = ProjectConverter.row(projects.find(value.getProjectId(), false));
        var account = UserAccountConverter.account(users.findById(value.getCreatedBy()));
        var role = projects.role(value.getProjectId(), value.getCreatedBy());

        if (project.isEmpty()
                || project.get().isArchived()
                || account.isEmpty()
                || !account.get().isEnabled()
                || role.isEmpty()
                || !access.permissions(role.get())
                        .contains(TaskRules.permission(value.getView().getType()))) {
            throw new HubException(ErrorCode.FORBIDDEN, "任务原主体权限已失效");
        }
    }

    /**
     * 导入重放以输入内容和选项为准，随机暂存路径与对象版本不能改变幂等语义。
     *
     * @param request 已授权提交。
     * @return 规范化请求摘要。
     */
    private String submissionHash(TaskSubmitRequest request) {
        if (request.getType() != TaskType.DATASET_IMPORT) {
            return TaskRules.digest(TaskRules.json(request));
        }

        var logical = new HashMap<>(request.getPayload());
        logical.remove("versionId");
        logical.remove("sourceKey");
        logical.remove("sourceVersionId");
        var snapshot =
                new TaskSubmitRequest(
                        request.getType(),
                        request.getName(),
                        logical,
                        request.getStorageBytes(),
                        request.getTokens());

        return TaskRules.digest(TaskRules.json(snapshot));
    }

    /**
     * 超预算时返回稳定的配额错误，而不是等数据库约束失败。
     *
     * @param value 当前任务。
     * @param storage 实际存储。
     * @param tokens 实际消耗。
     */
    private void ensureBudget(
            TaskRow value,
            long storage,
            long tokens) {
        if (storage < value.getView().getStorageBytes()
                || tokens < value.getView().getTokens()
                || !tasks.withinBudget(
                        value.getProjectId(), value.getQuotaReservationId(), storage, tokens)) {
            throw new HubException(ErrorCode.QUOTA_EXCEEDED, "任务实际用量不能突破预占上界");
        }
    }

    /**
     * 验证随机领取凭证摘要，旧领取者不能重放当前代次。
     *
     * @param value 当前任务。
     * @param token 请求中的凭证。
     */
    private void verifyToken(TaskRow value, String token) {
        if (token == null
                || value.getLeaseHash() == null
                || !MessageDigest.isEqual(
                        value.getLeaseHash().getBytes(StandardCharsets.UTF_8),
                        TaskRules.digest(token).getBytes(StandardCharsets.UTF_8))) {
            throw conflict("任务领取凭证已失效");
        }
    }

    /**
     * 拒绝暂停、终态和已经超时的领取。
     *
     * @param value 当前任务。
     */
    private void verifyActive(TaskRow value) {
        if (value.getView().getStatus() != TaskStatus.RUNNING
                || value.getLeaseUntil() == null
                || !value.getLeaseUntil().isAfter(OffsetDateTime.now(clock))) {
            throw conflict("任务租约已到期或任务未运行");
        }
    }

    /**
     * 保存状态并原子完成必要结算，终态不再清除摘要以支持同内容回报重放。
     *
     * @param value 当前锁定任务。
     * @param status 目标状态。
     */
    private void change(TaskRow value, TaskStatus status) {
        var old = value.getView().getStatus();
        TaskRules.transition(old, status);
        value.getView().setStatus(status);

        if (status != TaskStatus.RUNNING) {
            value.setWorkerId(null);
            value.setLeaseUntil(null);
        }
        tasks.save(value.getProjectId(), TaskConverter.entity(value));

        if (old != status) {
            tasks.event(
                    value.getProjectId(),
                    UUID.randomUUID().toString(),
                    TaskConverter.entity(value));
        }
        if (TaskRules.terminal(status)) {
            quotas.settleCompletedTask(value.getProjectId(), value.getView().getId());
        }
    }

    /**
     * 恢复当前项目内任务，禁止跨项目查找后再返回。
     *
     * @param project 项目。
     * @param id 任务。
     * @param lock 是否锁定。
     * @return 真实任务。
     */
    private TaskRow required(
            String project,
            String id,
            boolean lock) {
        return TaskConverter.row(tasks.find(project, id, lock))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "任务不存在"));
    }

    /**
     * 生成不包含输入正文的冲突错误。
     *
     * @param message 安全说明。
     * @return 领域冲突。
     */
    private HubException conflict(String message) {
        return new HubException(ErrorCode.CONFLICT, message);
    }

    /**
     * 生成安全的参数错误。
     *
     * @return 参数错误。
     */
    private HubException invalid() {
        return new HubException(ErrorCode.INVALID_ARGUMENT, "任务参数或观测不合法");
    }
}
