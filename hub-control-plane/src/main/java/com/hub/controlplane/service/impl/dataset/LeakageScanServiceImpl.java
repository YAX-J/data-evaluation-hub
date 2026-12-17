package com.hub.controlplane.service.impl.dataset;

import com.hub.controlplane.config.LeakageProperties;
import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.dataset.LeakageConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.entity.dataset.LeakageScanEntity;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.dataset.LeakageMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.dataset.LeakageScanService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.bo.dataset.LeakageVersion;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.LeakageMatchVO;
import com.hub.core.vo.dataset.LeakageReportVO;
import com.hub.core.vo.task.TaskRunVO;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 防泄漏提交、报告授权及发布卡点，与现有任务配额和审计共用事务。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class LeakageScanServiceImpl implements LeakageScanService {

    /** 项目边界与写锁。 */
    private final ProjectAccessService access;

    /** 当前请求主体。 */
    private final AccountService accounts;

    /** 真实版本。 */
    private final DatasetMapper datasets;

    /** 固定扫描及训练清单。 */
    private final LeakageMapper scans;

    /** 原导入与扫描任务状态。 */
    private final TaskMapper taskRows;

    /** 持久化队列及预算。 */
    private final TaskService tasks;

    /** 同事务审计。 */
    private final ProjectMapper projects;

    /** 不由用户控制的执行策略。 */
    private final LeakageProperties policy;

    /** {@inheritDoc} */
    @Override
    @Transactional
    public TaskRunVO submit(
            String project,
            String dataset,
            String version,
            String key) {
        access.require(project, Permission.DATASET_WRITE, true);
        var snapshot = required(project, dataset, version, true);

        if (key.length() > 128) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "提交键过长");
        }

        var prior = TaskConverter.row(taskRows.byKey(project, accounts.current().getId(), key));

        if (prior.isPresent()) {
            var task = prior.get();

            if (task.getView().getType() != TaskType.LEAKAGE_SCAN
                    || !dataset.equals(task.getPayload().get("datasetId"))
                    || !version.equals(task.getPayload().get("versionId"))
                    || LeakageConverter.report(
                                    scans.report(project, version, task.getView().getId()))
                            .isEmpty()) {
                throw conflict("同一提交键的扫描内容不一致");
            }

            // 重试返回最初冻结的任务；训练基线变化或版本发布不能改变重放结果。
            return task.getView();
        }

        var view = snapshot.getView();

        if (!view.getStatus().equals("DRAFT")
                || !view.isImportComplete()
                || view.getSampleCount() == 0
                || snapshot.getImportTaskId() == null
                || TaskConverter.row(taskRows.find(project, snapshot.getImportTaskId(), false))
                        .filter(row -> row.getView().getStatus() == TaskStatus.SUCCEEDED)
                        .isEmpty()) {
            throw conflict("只有完整导入的评测草稿能够扫描");
        }
        requireEvaluationOnly(snapshot);
        var training = LeakageConverter.training(scans.training(project));
        var baseline = baseline(training);
        var payload =
                Map.<String, Object>of(
                        "datasetId",
                        dataset,
                        "versionId",
                        version,
                        "candidateHash",
                        view.getContentHash(),
                        "baselineFingerprint",
                        baseline,
                        "ngramSize",
                        policy.getNgramSize(),
                        "similarityThreshold",
                        policy.getSimilarityThreshold(),
                        "maxPollutionRate",
                        policy.getMaxPollutionRate());
        var task =
                tasks.submit(
                        project,
                        key,
                        new TaskSubmitRequest(TaskType.LEAKAGE_SCAN, "数据集防泄漏扫描", payload, 0L, 0L));

        if (LeakageConverter.report(scans.report(project, version, task.getId())).isEmpty()) {
            var previous = scans.latest(project, version);

            if (previous.isPresent()
                    && TaskConverter.row(taskRows.find(project, previous.get(), false))
                            .filter(row -> !TaskRules.terminal(row.getView().getStatus()))
                            .isPresent()) {
                throw conflict("当前版本已有未结束的扫描");
            }

            int inserted =
                    scans.create(
                            project,
                            LeakageScanEntity.builder()
                                    .projectId(project)
                                    .taskId(task.getId())
                                    .versionId(version)
                                    .candidateHash(view.getContentHash())
                                    .baselineFingerprint(baseline)
                                    .candidateCount(view.getSampleCount())
                                    .ngramSize(policy.getNgramSize())
                                    .similarityThreshold(policy.getSimilarityThreshold())
                                    .maxPollutionRate(policy.getMaxPollutionRate())
                                    .build());

            if (inserted == 1) {
                // 固定训练清单按千条写入，报告、清单和草稿绑定在当前事务内提交。
                for (int start = 0; start < training.size(); start += 1000) {
                    scans.insertTraining(
                            project,
                            task.getId(),
                            training
                                    .subList(start, Math.min(start + 1000, training.size()))
                                    .stream()
                                    .map(LeakageVersion::getVersionId)
                                    .toList());
                }
                scans.bindVersion(project, task.getId(), version);
            }
            projects.audit(
                    project,
                    UUID.randomUUID().toString(),
                    accounts.current().getId(),
                    "LEAKAGE_SCAN_QUEUED",
                    version);
        }

        return task;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public LeakageReportVO latest(
            String project,
            String dataset,
            String version) {
        access.require(project, Permission.PROJECT_READ);
        required(project, dataset, version, false);

        return scans.latest(project, version)
                .flatMap(task -> LeakageConverter.report(scans.report(project, version, task)))
                .orElse(null);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<LeakageMatchVO> matches(
            String project,
            String dataset,
            String version,
            String task,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        required(project, dataset, version, false);
        var report =
                LeakageConverter.report(scans.report(project, version, task))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "扫描报告不存在"));

        return new PageVO<>(
                LeakageConverter.matches(
                        scans.matches(project, task, size, ((long) page - 1) * size)),
                report.getMatchedCount(),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public void requirePublishable(String project, DatasetVersionRow snapshot) {
        var splits = snapshot.getView().getSplits();
        long training = splits.getOrDefault("TRAIN", 0L);
        long evaluation = splits.getOrDefault("EVAL", 0L) + splits.getOrDefault("GOLD", 0L);

        if (training > 0 && evaluation > 0) {
            throw conflict("TRAIN 与 EVAL/GOLD 必须发布为独立版本");
        }
        if (evaluation == 0) {
            return;
        }

        var version = snapshot.getView().getId();
        var report =
                scans.latest(project, version)
                        .flatMap(
                                task ->
                                        LeakageConverter.report(
                                                scans.report(project, version, task)))
                        .orElseThrow(() -> new HubException(
                                ErrorCode.LEAKAGE_SCAN_REQUIRED, "评测版本发布前必须完成自动防泄漏扫描"));

        if (!report.getStatus().equals("PASSED")
                || report.getScannedCount() != report.getCandidateCount()
                || report.getCandidateCount() != snapshot.getView().getSampleCount()
                || !scans.matchesContent(
                        project, report.getTaskId(), snapshot.getView().getContentHash())
                || !baseline(LeakageConverter.training(scans.training(project)))
                        .equals(report.getBaselineFingerprint())
                || report.getNgramSize() != policy.getNgramSize()
                || report.getSimilarityThreshold() != policy.getSimilarityThreshold()
                || report.getMaxPollutionRate() != policy.getMaxPollutionRate()
                || TaskConverter.row(taskRows.find(project, report.getTaskId(), false))
                        .filter(row -> row.getView().getStatus() == TaskStatus.SUCCEEDED)
                        .isEmpty()) {
            throw new HubException(ErrorCode.LEAKAGE_SCAN_REQUIRED,
                    "扫描未通过、未完成或训练基线和策略已变化，请重新扫描");
        }
    }

    /**
     * 为套件、门禁及扫描统一拒绝任何训练分区。
     *
     * @param snapshot 待绑定版本。
     */
    public static void requireEvaluationOnly(DatasetVersionRow snapshot) {
        var splits = snapshot.getView().getSplits();

        if (splits.getOrDefault("TRAIN", 0L) > 0
                || splits.getOrDefault("EVAL", 0L) + splits.getOrDefault("GOLD", 0L) == 0) {
            throw new HubException(ErrorCode.EVALUATION_SPLIT_INVALID,
                    "评测数据必须为非空 EVAL/GOLD 分区，不能包含 TRAIN 分区");
        }
    }

    /**
     * 固定完整训练版本集合，不因分页丢失训练集。
     *
     * @param training 稳定排序训练清单。
     * @return 集合指纹。
     */
    public static String baseline(List<LeakageVersion> training) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            training.stream()
                    .sorted((left, right) -> left.getVersionId().compareTo(right.getVersionId()))
                    .forEach(
                            version ->
                                    digest.update(
                                            (version.getVersionId().length()
                                                            + ":"
                                                            + version.getVersionId()
                                                            + ":"
                                                            + version.getContentHash()
                                                            + "\n")
                                                    .getBytes(StandardCharsets.UTF_8)));

            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("摘要算法不可用");
        }
    }

    /**
     * 三重归属查询。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param lock 是否锁定。
     * @return 实际版本。
     */
    private DatasetVersionRow required(
            String project,
            String dataset,
            String version,
            boolean lock) {
        return DatasetConverter.row(datasets.version(project, dataset, version, lock))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集版本不存在"));
    }

    /**
     * 创建安全的发布冲突。
     *
     * @param message 安全说明。
     * @return 领域冲突。
     */
    private static HubException conflict(String message) {
        return new HubException(ErrorCode.CONFLICT, message);
    }
}
