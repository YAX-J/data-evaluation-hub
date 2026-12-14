package com.hub.controlplane.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.hub.controlplane.converter.project.QuotaConverter;
import com.hub.controlplane.entity.project.CompletedTaskQuotaProjection;
import com.hub.controlplane.entity.project.ProjectEntity;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.project.QuotaMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.impl.project.QuotaServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.project.QuotaReservation;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.dto.project.QuotaWriteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.project.QuotaVO;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 验证配额边界、溢出防护、请求键幂等及结算归属。 */
@ExtendWith(MockitoExtension.class)
class QuotaServiceTest {

    /** 权限入口。 */
    @Mock
    private ProjectAccessService access;

    /** 真实主体。 */
    @Mock
    private AccountService accounts;

    /** 配额账本。 */
    @Mock
    private QuotaMapper quotas;

    /** 项目审计。 */
    @Mock
    private ProjectMapper projects;

    /** 固定预算月份，验证 UTC 边界。 */
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-31T23:59:59Z"), ZoneOffset.UTC);

    /** 被测服务。 */
    private QuotaServiceImpl service;

    /** 初始化固定时钟的服务。 */
    @BeforeEach
    void setup() {
        service = new QuotaServiceImpl(access, accounts, quotas, projects, clock);
    }

    /** 在已有预占时，新申请不得突破剩余容量。 */
    @Test
    void rejectsQuotaOverflowWithoutWriting() {
        when(access.requireReservation("p", Permission.EVAL_WRITE)).thenReturn("u");
        when(quotas.findByKey("p", "u", "key")).thenReturn(Optional.empty());
        when(quotas.usage("p", "2026-12"))
                .thenReturn(QuotaConverter.entity(new QuotaVO(100, 50, 40, 100, 0, 0, "2026-12")));
        assertEquals(
                ErrorCode.QUOTA_EXCEEDED,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.reserve(
                                                "p",
                                                new QuotaReservationRequest(
                                                        "key", 11L, 1L, Permission.EVAL_WRITE)))
                        .getErrorCode());
        verify(quotas, never()).insertWithAudit(anyString(), any(), anyString());
    }

    /** 同键同内容返回原预占，即便配额已经耗尽也不重复扣减。 */
    @Test
    void replaysIdenticalReservationWithoutChargingAgain() {
        when(access.requireReservation("p", Permission.EVAL_WRITE)).thenReturn("u");
        when(quotas.findByKey("p", "u", "key"))
                .thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));
        assertEquals(
                "r",
                service.reserve(
                                "p",
                                new QuotaReservationRequest("key", 10L, 20L, Permission.EVAL_WRITE))
                        .getId());
        verify(quotas, never()).usage(anyString(), anyString());
        verify(quotas, never()).insertWithAudit(anyString(), any(), anyString());
    }

    /** 预占未生成对应审计时必须抛出异常，让事务回滚。 */
    @Test
    void rejectsMissingReservationAudit() {
        when(access.requireReservation("p", Permission.EVAL_WRITE)).thenReturn("u");
        when(quotas.usage("p", "2026-12"))
                .thenReturn(QuotaConverter.entity(new QuotaVO(100, 0, 0, 100, 0, 0, "2026-12")));
        when(quotas.insertWithAudit(eq("p"), any(), anyString())).thenReturn(0);
        var request = new QuotaReservationRequest("key", 0L, 1L, Permission.EVAL_WRITE);

        assertEquals(ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(HubException.class, () -> service.reserve("p", request)).getErrorCode());
    }

    /** 同键不同内容返回冲突，不能悄悄复用另一预算。 */
    @Test
    void rejectsDifferentPayloadForSameKey() {
        when(access.requireReservation("p", Permission.EVAL_WRITE)).thenReturn("u");
        when(quotas.findByKey("p", "u", "key"))
                .thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));
        assertEquals(
                ErrorCode.CONFLICT,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.reserve(
                                                "p",
                                                new QuotaReservationRequest(
                                                        "key", 10L, 21L, Permission.EVAL_WRITE)))
                        .getErrorCode());
    }

    /** 接近 Long 上界时使用减法检查，不能因加法溢出放行。 */
    @Test
    void rejectsCapacityThatWouldOverflowLong() {
        when(quotas.usage("p", "2026-12"))
                .thenReturn(
                        QuotaConverter.entity(
                                new QuotaVO(
                                        Long.MAX_VALUE,
                                        Long.MAX_VALUE - 1,
                                        2,
                                        0,
                                        0,
                                        0,
                                        "2026-12")));
        assertThrows(
                HubException.class,
                () -> service.update("p", new QuotaWriteRequest(Long.MAX_VALUE, 0L)));
        verify(quotas, never()).limits(anyString(), anyLong(), anyLong());
    }

    /** 项目读取权限不能用于任务预算预占。 */
    @Test
    void rejectsReadPermissionAsReservationScope() {
        assertEquals(
                ErrorCode.INVALID_ARGUMENT,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.reserve(
                                                "p",
                                                new QuotaReservationRequest(
                                                        "key", 0L, 0L, Permission.PROJECT_READ)))
                        .getErrorCode());
        verifyNoInteractions(quotas);
    }

    /** 预占记录不能由其他主体结算。 */
    @Test
    void rejectsSettlementByAnotherSubject() {
        when(access.requireSettlement("p", 0L)).thenReturn("other");
        when(quotas.find("p", "r"))
                .thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () -> service.settle("p", "r", new QuotaSettlementRequest(0L, 0L)))
                        .getErrorCode());
    }

    /** 实际用量超过预占不能入账。 */
    @Test
    void rejectsSettlementBeyondReservedCapacity() {
        when(access.requireSettlement("p", 11L)).thenReturn("u");
        when(quotas.find("p", "r"))
                .thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));
        assertThrows(
                HubException.class,
                () -> service.settle("p", "r", new QuotaSettlementRequest(11L, 0L)));
        verify(quotas, never()).settle(anyString(), anyString(), anyLong(), anyLong());
    }

    /** 相同结算幂等，后续更改实际用量被拒绝。 */
    @Test
    void settlementIsIdempotentAndImmutable() {
        when(access.requireSettlement("p", 3L)).thenReturn("u");
        when(quotas.find("p", "r"))
                .thenReturn(Optional.of(QuotaConverter.entity(reservation(true))));
        assertTrue(service.settle("p", "r", new QuotaSettlementRequest(3L, 4L)).isSettled());
        assertEquals(
                ErrorCode.CONFLICT,
                assertThrows(
                                HubException.class,
                                () -> service.settle("p", "r", new QuotaSettlementRequest(3L, 5L)))
                        .getErrorCode());
        verify(quotas, never()).settle(anyString(), anyString(), anyLong(), anyLong());
    }

    /** 缓存命中或取消时仍需释放预占和写入审计，两个汇总表均不应发生零增量写入。 */
    @Test
    void settlesAndAuditsZeroUsageWithoutRewritingAggregates() {
        when(access.requireSettlement("p", 0L)).thenReturn("u");
        when(quotas.find("p", "r")).thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));

        assertTrue(service.settle("p", "r", new QuotaSettlementRequest(0L, 0L)).isSettled());

        verify(quotas).settle("p", "r", 0L, 0L);
        verify(projects).audit(eq("p"), anyString(), eq("u"), eq("QUOTA_SETTLED"), eq("r"));
        verify(quotas, never()).addStorageUsage(anyString(), anyLong());
        verify(quotas, never()).addMonthlyUsage(anyString(), anyString(), anyLong());
    }

    /** 仅增加存储的导入任务不应产生空月账。 */
    @Test
    void writesOnlyStorageForUnmeteredImport() {
        when(access.requireSettlement("p", 3L)).thenReturn("u");
        when(quotas.find("p", "r")).thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));

        assertTrue(service.settle("p", "r", new QuotaSettlementRequest(3L, 0L)).isSettled());

        verify(quotas).addStorageUsage("p", 3L);
        verify(quotas, never()).addMonthlyUsage(anyString(), anyString(), anyLong());
    }

    /** 外部结算不得超支，已完成推理的真实超额必须进入月账。 */
    @Test
    void settlesOnlyVerifiedTaskOverage() {
        when(access.requireSettlement("p", 0L)).thenReturn("u");
        when(quotas.find("p", "r")).thenReturn(Optional.of(QuotaConverter.entity(reservation(false))));
        assertThrows(HubException.class, () -> service.settle("p", "r", new QuotaSettlementRequest(0L, 24L)));
        when(projects.find("p", true)).thenReturn(Optional.of(ProjectEntity.builder().id("p").build()));
        when(quotas.completedTask("p", "task"))
                .thenReturn(Optional.of(new CompletedTaskQuotaProjection("r", "u", 0L, 24L)));
        assertTrue(service.settleCompletedTask("p", "task").isSettled());
        verify(quotas).settle("p", "r", 0L, 24L);
        verify(quotas, never()).addStorageUsage(anyString(), anyLong());
        verify(quotas).addMonthlyUsage("p", "2026-12", 24L);
    }

    /**
     * 构造固定项目与主体的预占。
     *
     * @param settled 是否已结算。
     * @return 预占载体。
     */
    private QuotaReservation reservation(boolean settled) {
        return new QuotaReservation(
                "r",
                "p",
                "u",
                "key",
                10,
                20,
                "2026-12",
                Permission.EVAL_WRITE,
                settled,
                settled ? 3L : null,
                settled ? 4L : null);
    }
}
