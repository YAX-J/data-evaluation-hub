package com.hub.controlplane.database;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 通过独立 JDBC 连接观察本轮控制面池，避免占用被测池或输出 SQL、参数与后端进程号。 */
final class PoolContentionProbe implements AutoCloseable {

    /** 只统计本次测试标记的会话，锁等待年龄取自未授予锁的 waitstart。 */
    private static final String WAITS = """
            SELECT count(*) AS waiting,
                   count(*) FILTER (WHERE cardinality(pg_blocking_pids(a.pid)) > 0) AS blocked,
                   count(*) FILTER (WHERE a.query ILIKE ANY (ARRAY['%FROM projects%FOR UPDATE%',
                       '%FROM projects%FOR NO KEY UPDATE%', '%FROM projects%FOR KEY SHARE%'])) AS project_writes,
                   count(*) FILTER (WHERE a.query ILIKE '%INSERT INTO project_monthly_usage%') AS monthly_writes,
                   count(*) FILTER (WHERE a.query ILIKE '%FROM quota_reservations%FOR UPDATE%') AS reservations,
                   count(*) FILTER (WHERE a.query ILIKE '%spring_session%') AS sessions,
                   coalesce(max(extract(epoch FROM clock_timestamp() - l.waitstart) * 1000), 0) AS age_ms
            FROM pg_stat_activity a JOIN pg_locks l ON a.pid = l.pid AND NOT l.granted
            WHERE a.datname = current_database() AND a.application_name = ? AND a.wait_event_type = 'Lock'
            """;

    /** 采样连接不通过 HikariCP 获取，调用者持有其生命周期。 */
    private final PreparedStatement statement;

    /** 连接池实时状态。 */
    private final HikariPoolMXBean pool;

    /** 只读取对应连接池的 Micrometer 计量。 */
    private final Timer acquisition;

    /** 借用超时累计数。 */
    private final Counter timeouts;

    /** 阶段开始时已完成的连接借用次数。 */
    private final long initialCount;

    /** 阶段开始时累计借用耗时，单位毫秒。 */
    private final double initialMillis;

    /** 阶段开始时连接池超时数。 */
    private final double initialTimeouts;

    /** 被测连接池容量。 */
    private final int capacity;

    /** 本阶段观测次数。 */
    private int samples;

    /** 观察到的同时借出连接峰值。 */
    private int activePeak;

    /** 观察到的同时等待连接的线程数峰值。 */
    private int pendingPeak;

    /** 至少有一个线程等待借用连接的采样次数。 */
    private int pendingSamples;

    /** 所有采样点等待线程数之和，含零排队采样。 */
    private long pendingTotal;

    /** 同时等待数据库锁的会话峰值。 */
    private int waitingPeak;

    /** 由数据库确认存在阻塞者的采样次数。 */
    private int blockedSamples;

    /** 观察到项目写锁等待的采样次数。 */
    private int projectSamples;

    /** 月账累计写入等待的采样次数。 */
    private int monthlySamples;

    /** 单笔预占加锁等待的采样次数。 */
    private int reservationSamples;

    /** 观察到会话表锁等待的采样次数。 */
    private int sessionSamples;

    /** 数据库锁等待的最大已观测年龄，并非完整等待时长。 */
    private double oldestWaitMs;

    /**
     * 绑定本次连接池和数据库会话标记，剔除启动、登录和其他用例的累计值。
     *
     * @param observer 独立且自动提交的测试连接。
     * @param application 本轮专用的 PostgreSQL 应用名。
     * @param source 被测控制面连接池。
     * @param metrics 当前应用实际注册的指标。
     * @throws SQLException 采样连接初始化失败。
     */
    PoolContentionProbe(Connection observer, String application, HikariDataSource source, MeterRegistry metrics)
            throws SQLException {
        pool = source.getHikariPoolMXBean();
        capacity = source.getMaximumPoolSize();
        acquisition = metrics.get("hikaricp.connections.acquire").tag("pool", source.getPoolName()).timer();
        timeouts = metrics.get("hikaricp.connections.timeout").tag("pool", source.getPoolName()).counter();
        initialCount = acquisition.count();
        initialMillis = acquisition.totalTime(TimeUnit.MILLISECONDS);
        initialTimeouts = timeouts.count();
        statement = observer.prepareStatement(WAITS);
        statement.setQueryTimeout(2);
        statement.setString(1, application);
    }

    /**
     * 一次采样只读连接池和数据库状态，聚合值不保留任何查询文本。
     *
     * @return 是否同一轮观测到了项目行锁阻塞与应用连接池排队。
     * @throws SQLException PostgreSQL 无法返回观测数据。
     */
    boolean sample() throws SQLException {
        int pending = pool.getThreadsAwaitingConnection();
        pendingTotal += pending;
        pendingPeak = Math.max(pendingPeak, pending);
        activePeak = Math.max(activePeak, pool.getActiveConnections());
        if (pending > 0) {
            pendingSamples++;
        }
        try (var row = statement.executeQuery()) {
            if (!row.next()) {
                throw new SQLException("未取得锁等待统计");
            }
            samples++;
            waitingPeak = Math.max(waitingPeak, row.getInt("waiting"));
            oldestWaitMs = Math.max(oldestWaitMs, row.getDouble("age_ms"));
            boolean blocked = row.getInt("blocked") > 0;
            boolean project = row.getInt("project_writes") > 0;
            if (blocked) {
                blockedSamples++;
            }
            if (project) {
                projectSamples++;
            }
            if (row.getInt("monthly_writes") > 0) {
                monthlySamples++;
            }
            if (row.getInt("reservations") > 0) {
                reservationSamples++;
            }
            if (row.getInt("sessions") > 0) {
                sessionSamples++;
            }
            return blocked && project && pending > 0;
        }
    }

    /**
     * 按阶段输出脱敏统计，连接借用均值包含立即取得连接的请求。
     *
     * @return 连接池与数据库分项证据。
     */
    Map<String, Object> summary() {
        long count = acquisition.count() - initialCount;
        double millis = acquisition.totalTime(TimeUnit.MILLISECONDS) - initialMillis;
        var result = new LinkedHashMap<String, Object>();
        result.put("samples", samples);
        result.put("poolCapacity", capacity);
        result.put("activePeak", activePeak);
        result.put("pendingPeak", pendingPeak);
        result.put("pendingSamples", pendingSamples);
        result.put("meanPending", samples == 0 ? null : (double) pendingTotal / samples);
        result.put("acquisitions", count);
        result.put("meanAcquireMs", count == 0 ? null : millis / count);
        result.put("acquireTimeouts", (long) (timeouts.count() - initialTimeouts));
        result.put("lockWaitersPeak", waitingPeak);
        result.put("oldestObservedWaitMs", oldestWaitMs);
        result.put("blockedSamples", blockedSamples);
        result.put("projectLockSamples", projectSamples);
        result.put("monthlyLockSamples", monthlySamples);
        result.put("reservationLockSamples", reservationSamples);
        result.put("sessionLockSamples", sessionSamples);
        return result;
    }

    /**
     * 释放观测语句，保留调用方创建的连接。
     *
     * @throws SQLException 释放失败。
     */
    @Override
    public void close() throws SQLException {
        statement.close();
    }
}
