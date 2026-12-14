package com.hub.controlplane.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.service.project.QuotaReservationAdmission;
import com.hub.controlplane.service.project.QuotaService;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 验证同项目排队边界、跨项目隔离和故障后许可释放。 */
class QuotaReservationAdmissionTest {

    /** 事务服务替身，验证未获准的调用不会开启预占事务。 */
    private final QuotaService quotas = mock(QuotaService.class);

    /** 使用独立指标表核对每次准入。 */
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    /** 测试预算。 */
    private final QuotaReservationRequest request = new QuotaReservationRequest("key", 0L, 1L, Permission.EVAL_WRITE);

    /**
     * 将同项目名额设为一，检查等待超时不会阻塞其他项目，也不会提前归还持有者的许可。
     *
     * @throws Exception 线程同步失败。
     */
    @Test
    void boundsWaitWithoutBlockingOtherProjects() throws Exception {
        var properties = new GovernanceProperties();
        properties.setReservationConcurrency(1);
        var admission = new QuotaReservationAdmission(quotas, properties, metrics);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return null;
        }).when(quotas).reserve("a", request);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = executor.submit(() -> admission.reserve("a", request));
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                admission.reserve("b", request);
                verify(quotas).reserve("b", request);
                var failure = assertThrows(HubException.class, () -> admission.reserve("a", request));
                assertEquals(ErrorCode.SERVICE_UNAVAILABLE, failure.getErrorCode());
                verify(quotas).reserve("a", request);
            } finally {
                release.countDown();
            }
            holder.get(3, TimeUnit.SECONDS);
        }
        admission.reserve("a", request);
        verify(quotas, times(2)).reserve("a", request);
        assertEquals(4, metrics.get("hub.quota.admission.wait").timer().count());
    }

    /** 事务失败原样透传，后续调用仍能进入，关闭排队时不记录等待。 */
    @Test
    void releasesPermitOnFailureAndSupportsBypass() {
        var properties = new GovernanceProperties();
        properties.setReservationConcurrency(1);
        var admission = new QuotaReservationAdmission(quotas, properties, metrics);
        doAnswer(call -> {
            throw new HubException(ErrorCode.FORBIDDEN, "拒绝");
        }).when(quotas).reserve("a", request);

        for (int i = 0; i < 2; i++) {
            assertEquals(ErrorCode.FORBIDDEN,
                    assertThrows(HubException.class, () -> admission.reserve("a", request)).getErrorCode());
        }
        properties.setReservationConcurrency(0);
        new QuotaReservationAdmission(quotas, properties, metrics).reserve("b", request);
        verify(quotas).reserve("b", request);
        assertEquals(2, metrics.get("hub.quota.admission.wait").timer().count());
    }

    /** 中断等待时保留线程的中断状态，不触发写入。 */
    @Test
    void restoresInterruptBeforeStartingTransaction() {
        var admission = new QuotaReservationAdmission(quotas, new GovernanceProperties(), metrics);
        Thread.currentThread().interrupt();
        try {
            assertEquals(ErrorCode.SERVICE_UNAVAILABLE,
                    assertThrows(HubException.class, () -> admission.reserve("a", request)).getErrorCode());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verify(quotas, times(0)).reserve("a", request);
    }
}
