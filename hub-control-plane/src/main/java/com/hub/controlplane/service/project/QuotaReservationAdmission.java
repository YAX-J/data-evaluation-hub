package com.hub.controlplane.service.project;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.project.QuotaReservationVO;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 在内部 HTTP 入口按项目排队，避免等待相同项目行锁的预占事务长期占满连接池。 */
@Service
@Profile("middleware")
@Validated
public class QuotaReservationAdmission {

    /** 仅在有活跃请求时持有项目键，不缓存项目权限、主体或账目。 */
    private final ConcurrentHashMap<String, Queue> queues = new ConcurrentHashMap<>();

    /** 原有事务性预占服务，仍逐次执行鉴权、锁定及幂等检查。 */
    private final QuotaService quotas;

    /** 每个项目在当前实例可以同时进入数据库的外部预占数，零表示关闭。 */
    private final int concurrency;

    /** 等待耗时包含立即获准的请求，不按项目打标签。 */
    private final Timer waitTime;

    /**
     * 从启动配置取得固定并发上限。
     *
     * @param quotas 事务性配额服务。
     * @param properties 控制面治理参数。
     * @param metrics 统一指标注册表。
     */
    public QuotaReservationAdmission(QuotaService quotas, GovernanceProperties properties, MeterRegistry metrics) {
        this.quotas = quotas;
        this.concurrency = properties.getReservationConcurrency();
        this.waitTime = metrics.timer("hub.quota.admission.wait");
    }

    /**
     * 仅供已验证服务身份和 CSRF 的非事务入口使用。任务提交已经持有项目锁，必须直接调用原服务。
     *
     * @param projectId 项目标识。
     * @param request 待校验的预占请求。
     * @return 事务提交后的预占结果。
     * @throws HubException 等待超时、中断或预占被拒绝。
     */
    public QuotaReservationVO reserve(String projectId, QuotaReservationRequest request) {
        if (concurrency == 0) {
            return quotas.reserve(projectId, request);
        }
        // 在同一键的原子操作中登记引用，避免最后一个请求退出时移除仍有等待者的队列。
        var queue = queues.compute(projectId, (key, existing) -> {
            var current = existing == null ? new Queue(concurrency) : existing;
            current.references++;
            return current;
        });
        boolean acquired = false;
        try {
            long start = System.nanoTime();
            try {
                acquired = queue.permits.tryAcquire(2, TimeUnit.SECONDS);
            } finally {
                waitTime.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            }
            if (!acquired) {
                throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "项目预占繁忙，请使用原请求键重试");
            }
            return quotas.reserve(projectId, request);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "预占等待已中断");
        } finally {
            if (acquired) {
                queue.permits.release();
            }
            queues.compute(projectId, (key, current) -> {
                current.references--;
                return current.references == 0 ? null : current;
            });
        }
    }

    /** 项目内的公平队列，引用计数仅在对应键的 compute 内访问。 */
    private static final class Queue {

        /** 限制持有数据库连接的并发数。 */
        private final Semaphore permits;

        /** 正在等待和执行中的请求总数。 */
        private int references;

        /**
         * 创建先进先出的许可队列。
         *
         * @param concurrency 允许并发的事务数。
         */
        private Queue(int concurrency) {
            permits = new Semaphore(concurrency, true);
        }
    }
}
