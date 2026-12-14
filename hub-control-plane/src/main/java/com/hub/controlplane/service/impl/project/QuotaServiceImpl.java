package com.hub.controlplane.service.impl.project;

import com.hub.controlplane.converter.project.ProjectConverter;
import com.hub.controlplane.converter.project.QuotaConverter;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.project.QuotaMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.project.QuotaService;
import com.hub.core.bo.project.QuotaReservation;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.dto.project.QuotaWriteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.project.QuotaReservationVO;
import com.hub.core.vo.project.QuotaVO;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 串行校验新增预算，按单笔预占串行结算，项目治理和任务超支始终持有项目排他锁。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class QuotaServiceImpl implements QuotaService {

    /** 项目授权入口。 */
    private final ProjectAccessService access;

    /** 当前主体。 */
    private final AccountService accounts;

    /** 配额账本访问。 */
    private final QuotaMapper quotas;

    /** 项目及同事务审计。 */
    private final ProjectMapper projects;

    /** 可测试的 UTC 时钟。 */
    private final Clock clock;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public QuotaVO get(String projectId) {
        access.require(projectId, Permission.PROJECT_READ);
        return QuotaConverter.usage(quotas.usage(projectId, month()));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public QuotaVO update(String projectId, QuotaWriteRequest request) {
        access.require(projectId, Permission.PROJECT_MANAGE, true);
        var usage = QuotaConverter.usage(quotas.usage(projectId, month()));
        ensure(
                usage.getStorageUsedBytes(),
                usage.getStorageReservedBytes(),
                0,
                request.getStorageLimitBytes());
        ensure(
                usage.getMonthlyTokensUsed(),
                usage.getMonthlyTokensReserved(),
                0,
                request.getMonthlyTokenLimit());
        quotas.limits(projectId, request.getStorageLimitBytes(), request.getMonthlyTokenLimit());
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "QUOTA_UPDATED",
                projectId);

        return QuotaConverter.usage(quotas.usage(projectId, month()));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public QuotaReservationVO reserve(String projectId, QuotaReservationRequest request) {
        if (!Set.of(
                        Permission.DATASET_WRITE,
                        Permission.PIPELINE_WRITE,
                        Permission.EVAL_WRITE,
                        Permission.GATE_WRITE)
                .contains(request.getPermission())) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "该权限不能用于任务预算预占");
        }
        var subject = access.requireReservation(projectId, request.getPermission());
        var prior =
                QuotaConverter.reservation(
                        quotas.findByKey(projectId, subject, request.getRequestKey()));

        if (prior.isPresent()) {
            var value = prior.get();

            if (value.getStorageBytes() != request.getStorageBytes()
                    || value.getTokens() != request.getTokens()
                    || value.getPermission() != request.getPermission()) {
                throw new HubException(ErrorCode.CONFLICT, "同一请求键的预占内容不一致");
            }

            return view(value);
        }

        // 同一 SQL 快照要么看到未结预占，要么看到实际用量。并行同步结算不能增加两者之和。
        var budgetMonth = month();
        var usage = QuotaConverter.usage(quotas.usage(projectId, budgetMonth));
        ensure(
                usage.getStorageUsedBytes(),
                usage.getStorageReservedBytes(),
                request.getStorageBytes(),
                usage.getStorageLimitBytes());
        // 超支后只阻止新增 Token 消耗，存储类任务仍可申请独立配额。
        if (request.getTokens() > 0) {
            ensure(
                    usage.getMonthlyTokensUsed(),
                    usage.getMonthlyTokensReserved(),
                    request.getTokens(),
                    usage.getMonthlyTokenLimit());
        }
        var value =
                new QuotaReservation(
                        UUID.randomUUID().toString(),
                        projectId,
                        subject,
                        request.getRequestKey(),
                        request.getStorageBytes(),
                        request.getTokens(),
                        budgetMonth,
                        request.getPermission(),
                        false,
                        null,
                        null);
        if (quotas.insertWithAudit(projectId, QuotaConverter.entity(value), UUID.randomUUID().toString()) != 1) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "预占审计写入失败");
        }

        return view(value);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public QuotaReservationVO settle(
            String projectId,
            String reservationId,
            QuotaSettlementRequest request) {
        var subject = access.requireSettlement(projectId, request.getStorageBytes());
        var value =
                QuotaConverter.reservation(quotas.find(projectId, reservationId))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "预占记录不存在"));

        return complete(value, request, subject, false);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public QuotaReservationVO settleCompletedTask(String projectId, String taskId) {
        ProjectConverter.row(projects.find(projectId, true))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "项目不存在"));
        var usage =
                QuotaConverter.completed(quotas.completedTask(projectId, taskId))
                        .orElseThrow(() -> new HubException(ErrorCode.CONFLICT, "只能结算已终止任务"));
        var value =
                QuotaConverter.reservation(quotas.find(projectId, usage.getReservationId()))
                        .orElseThrow(() -> new HubException(ErrorCode.CONFLICT, "任务预占绑定不存在"));

        return complete(
                value,
                new QuotaSettlementRequest(usage.getStorageBytes(), usage.getTokens()),
                usage.getSubjectId(), true);
    }

    /**
     * 同事务核对归属、预算和重复结算，统一同步及异步结算行为。
     *
     * @param value 已锁项目下的预占。
     * @param request 实际用量。
     * @param subject 经过会话或任务绑定验证的主体。
     * @param fromTask 用量是否来自数据库中已终止任务。
     * @return 已结算视图。
     */
    private QuotaReservationVO complete(
            QuotaReservation value,
            QuotaSettlementRequest request,
            String subject,
            boolean fromTask) {
        if (!value.getSubjectId().equals(subject)) {
            throw new HubException(ErrorCode.FORBIDDEN, "不能结算其他主体的预占");
        }
        if (value.isSettled()) {
            if (!Objects.equals(value.getActualStorageBytes(), request.getStorageBytes())
                    || !Objects.equals(value.getActualTokens(), request.getTokens())) {
                throw new HubException(ErrorCode.CONFLICT, "重复结算的用量不一致");
            }
            return view(value);
        }
        if (request.getStorageBytes() > value.getStorageBytes()
                || (request.getTokens() > value.getTokens() && (!fromTask || value.getPermission() != Permission.EVAL_WRITE))) {
            throw new HubException(ErrorCode.QUOTA_EXCEEDED, "实际用量不能突破预占上界");
        }
        quotas.settle(
                value.getProjectId(),
                value.getId(),
                request.getStorageBytes(),
                request.getTokens());
        // 即使用量为零也要完成结算并审计。只跳过零增量汇总，避免持锁时产生无意义的行版本。
        if (request.getStorageBytes() > 0) {
            quotas.addStorageUsage(value.getProjectId(), request.getStorageBytes());
        }
        if (request.getTokens() > 0) {
            quotas.addMonthlyUsage(value.getProjectId(), month(), request.getTokens());
        }
        projects.audit(
                value.getProjectId(),
                UUID.randomUUID().toString(),
                subject,
                "QUOTA_SETTLED",
                value.getId());
        value.setSettled(true);

        return view(value);
    }

    /**
     * 使用减法进行容量判断，避免接近 Long 上界时加法溢出导致放行。
     *
     * @param used 已用容量。
     * @param reserved 未结算预占。
     * @param requested 新申请容量。
     * @param limit 上限。
     */
    private void ensure(
            long used,
            long reserved,
            long requested,
            long limit) {
        if (used > limit || reserved > limit - used || requested > limit - used - reserved) {
            throw new HubException(ErrorCode.QUOTA_EXCEEDED, "项目配额不足");
        }
    }

    /**
     * 读取统一 UTC 月份，避免不同服务本地时区造成重复预算。
     *
     * @return yyyy-MM 月份。
     */
    private String month() {
        return YearMonth.now(clock.withZone(ZoneOffset.UTC)).toString();
    }

    /**
     * 转换预占响应，不泄露其他主体信息。
     *
     * @param value 已授权预占。
     * @return 预占视图。
     */
    private QuotaReservationVO view(QuotaReservation value) {
        return new QuotaReservationVO(
                value.getId(),
                value.getRequestKey(),
                value.getStorageBytes(),
                value.getTokens(),
                value.getMonth(),
                value.isSettled());
    }
}
