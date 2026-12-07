package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.dataset.LeakageConverter;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.dataset.LeakageMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.LeakageMatchVO;
import com.hub.core.vo.task.TaskLeaseVO;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 扫描检查点、报告与任务结算的短事务，禁止旧领取者覆盖新结果。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class LeakageScanTransactions {

    /** 统一任务租约。 */
    private final TaskService tasks;

    /** 实际扫描与疑似项。 */
    private final LeakageMapper scans;

    /** 固定版本内容。 */
    private final DatasetMapper datasets;

    /** 异步主体审计。 */
    private final ProjectMapper projects;

    /**
     * 完整比较一条候选后原子保存疑似项和断点。
     *
     * @param lease 当前领取。
     * @param count 已比较总数。
     * @param match 最佳匹配，没有匹配为 null。
     */
    @Transactional
    public void checkpoint(
            TaskLeaseVO lease,
            long count,
            LeakageMatchVO match) {
        var task =
                tasks.requireLease(
                        lease.getProjectId(), lease.getTask().getId(), lease.getLeaseToken());
        String version = (String) task.getPayload().get("versionId");
        var report =
                LeakageConverter.report(
                                scans.report(lease.getProjectId(), version, task.getView().getId()))
                        .orElseThrow();

        if (task.getView().getType() != TaskType.LEAKAGE_SCAN
                || !report.getStatus().equals("PENDING")
                || count != report.getScannedCount() + 1
                || count > report.getCandidateCount()) {
            throw new HubException(ErrorCode.CONFLICT, "扫描检查点与任务不一致");
        }
        if (match != null) {
            scans.match(
                    lease.getProjectId(), task.getView().getId(), LeakageConverter.entity(match));
        }
        scans.progress(lease.getProjectId(), task.getView().getId(), count);
        int progress = (int) Math.min(99, count * 100 / report.getCandidateCount());
        tasks.update(
                lease.getProjectId(),
                task.getView().getId(),
                new TaskUpdateRequest(
                        lease.getLeaseToken(),
                        TaskStatus.RUNNING,
                        progress,
                        Map.of("scanned", count),
                        0L,
                        0L,
                        BigDecimal.ZERO,
                        null));
    }

    /**
     * 全量比较完成后冻结报告，扫描执行成功与污染通过分开记录。
     *
     * @param lease 当前领取。
     */
    @Transactional
    public void complete(TaskLeaseVO lease) {
        var task =
                tasks.requireLease(
                        lease.getProjectId(), lease.getTask().getId(), lease.getLeaseToken());
        String project = task.getProjectId();
        String version = (String) task.getPayload().get("versionId");
        String dataset = (String) task.getPayload().get("datasetId");
        var report =
                LeakageConverter.report(scans.report(project, version, task.getView().getId()))
                        .orElseThrow();
        var snapshot =
                DatasetConverter.row(datasets.version(project, dataset, version, true))
                        .orElseThrow();

        if (task.getView().getType() != TaskType.LEAKAGE_SCAN
                || report.getScannedCount() != report.getCandidateCount()
                || !scans.matchesContent(
                        project, task.getView().getId(), snapshot.getView().getContentHash())
                || !scans.latest(project, version).orElse("").equals(task.getView().getId())) {
            throw new HubException(ErrorCode.CONFLICT, "扫描产物与版本不一致");
        }

        String status =
                (double) report.getMatchedCount() / report.getCandidateCount()
                                > report.getMaxPollutionRate()
                        ? "FAILED"
                        : "PASSED";
        scans.complete(project, task.getView().getId(), status);
        scans.completeVersion(project, task.getView().getId(), status);
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                task.getCreatedBy(),
                "LEAKAGE_SCAN_" + status,
                version);
        tasks.completeLeakage(project, task.getView().getId(), lease.getLeaseToken());
    }
}
