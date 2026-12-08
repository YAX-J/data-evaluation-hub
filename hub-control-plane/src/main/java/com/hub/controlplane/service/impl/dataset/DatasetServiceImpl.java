package com.hub.controlplane.service.impl.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.entity.dataset.DatasetEntity;
import com.hub.controlplane.entity.dataset.DatasetRefEntity;
import com.hub.controlplane.entity.dataset.DatasetReviewEntity;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.dataset.DatasetFingerprint;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.dataset.DatasetService;
import com.hub.controlplane.service.dataset.LeakageScanService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.dto.dataset.DatasetRefRequest;
import com.hub.core.dto.dataset.DatasetReviewRequest;
import com.hub.core.dto.dataset.DatasetWriteRequest;
import com.hub.core.dto.dataset.HistoricalPrivacyAttestationRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.PrivacyEvidenceKind;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetDiffVO;
import com.hub.core.vo.dataset.DatasetRefVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.dataset.PrivacyEvidenceVO;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 数据集服务层的租户校验、人工发布审核与不可变版本规则。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class DatasetServiceImpl implements DatasetService {

    /** 每个公开读写入口独立授权。 */
    private final ProjectAccessService access;

    /** 控制面数据集持久化。 */
    private final DatasetMapper datasets;

    /** 同事务审计。 */
    private final ProjectMapper projects;

    /** 当前真实主体。 */
    private final AccountService accounts;

    /** 实际任务完成状态。 */
    private final TaskMapper tasks;

    /** 完整目录摘要计算。 */
    private final DatasetFingerprint fingerprint;

    /** 私有对象存储。 */
    private final DatasetObjectStore store;

    /** 有界私有分片读取。 */
    private final DatasetSampleReader reader;

    /** 自动防泄漏与分区发布卡点。 */
    private final LeakageScanService leakage;

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVO create(String project, DatasetWriteRequest request) {
        access.require(project, Permission.DATASET_WRITE, true);
        var id = UUID.randomUUID().toString();
        datasets.insert(
                project,
                DatasetEntity.builder()
                        .id(id)
                        .projectId(project)
                        .name(request.getName())
                        .description(request.getDescription())
                        .modality(request.getModality().name())
                        .build());
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "DATASET_CREATED",
                id);

        return requiredDataset(project, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public DatasetVO get(String project, String dataset) {
        access.require(project, Permission.PROJECT_READ);
        return requiredDataset(project, dataset);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetVO> list(
            String project,
            String query,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        var term = Objects.requireNonNullElse(query, "");

        if (term.length() > 200) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "关键词过长");
        }

        return new PageVO<>(
                DatasetConverter.views(
                        datasets.list(project, term, size, ((long) page - 1) * size)),
                datasets.count(project, term),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetVersionVO> versions(
            String project,
            String dataset,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        requiredDataset(project, dataset);

        return new PageVO<>(
                DatasetConverter.versions(
                        datasets.versions(project, dataset, size, ((long) page - 1) * size)),
                datasets.versionCount(project, dataset),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public DatasetVersionVO version(String project, String dataset, String version) {
        access.require(project, Permission.PROJECT_READ);
        return requiredVersion(project, dataset, version, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetSampleVO> samples(
            String project,
            String dataset,
            String version,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        var snapshot = requiredVersion(project, dataset, version, false);
        var values = reader.read(project, version, ((long) page - 1) * size, size);

        return new PageVO<>(values, snapshot.getView().getSampleCount(), page, size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVersionVO review(
            String project,
            String dataset,
            String version,
            DatasetReviewRequest request) {
        access.require(project, Permission.PROJECT_MANAGE, true);
        var snapshot = requiredVersion(project, dataset, version, true);
        requireComplete(snapshot);

        if (!snapshot.getView().getStatus().equals("DRAFT")) {
            throw conflict("已发布版本的审核记录不可修改");
        }

        var privacyPassed = Boolean.TRUE.equals(request.getPrivacyPassed());
        var evidenceKind = requireEvidence(request, snapshot, privacyPassed);
        var subject = accounts.current().getId();
        String attestedBy = null;
        OffsetDateTime attestedAt = null;

        if (privacyPassed && evidenceKind == PrivacyEvidenceKind.MANUAL_ATTESTATION) {
            attestedBy = subject;
            attestedAt = OffsetDateTime.now();
        }
        datasets.insertReview(
                project,
                DatasetReviewEntity.builder()
                        .id(UUID.randomUUID().toString())
                        .projectId(project)
                        .versionId(version)
                        .reviewedBy(subject)
                        .privacyPassed(privacyPassed)
                        .leakagePassed(request.getLeakagePassed())
                        .reason(request.getReason())
                        .build());
        datasets.reviewStatuses(
                project,
                version,
                privacyPassed ? "PASSED" : "FAILED",
                request.getLeakagePassed() ? "PASSED" : "FAILED",
                evidenceKind == null ? null : evidenceKind.name(),
                attestedBy,
                attestedAt,
                privacyPassed ? request.getReason() : null);
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                subject,
                "DATASET_MANUALLY_REVIEWED",
                version);

        if (privacyPassed && evidenceKind != null) {
            // 审计动作携带证据种类，资源列保留版本标识以避免超过既有列长度。
            projects.audit(
                    project,
                    UUID.randomUUID().toString(),
                    subject,
                    "DATASET_PRIVACY_EVIDENCE_BOUND_" + evidenceKind.name(),
                    version);
        }

        return requiredVersion(project, dataset, version, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVersionVO attestHistoricalPrivacy(
            String project, String dataset, String version, HistoricalPrivacyAttestationRequest request) {
        access.require(project, Permission.PROJECT_MANAGE, true);
        var view = requiredVersion(project, dataset, version, true).getView();

        if (!"PUBLISHED".equals(view.getStatus()) || !"PASSED".equals(view.getPrivacyStatus())) {
            throw conflict("仅已通过隐私复核的历史发布版本可补录");
        }

        var subject = accounts.current().getId();
        if (view.getPrivacyEvidence() != null
                || datasets.insertHistoricalAttestation(project, dataset, version, subject, request.getReason().strip()) != 1) {
            throw conflict("版本已具备隐私证据，无法重复补录");
        }

        projects.audit(project, UUID.randomUUID().toString(), subject, "DATASET_HISTORICAL_PRIVACY_ATTESTED", version);
        return requiredVersion(project, dataset, version, false).getView();
    }

    /**
     * 校验隐私复核请求与版本已落库证据的匹配关系。
     *
     * @param request 审核请求。
     * @param snapshot 当前版本。
     * @param privacyPassed 是否声明隐私通过。
     * @return 本次实际绑定的证据种类；复核不通过时为空。
     */
    private PrivacyEvidenceKind requireEvidence(
            DatasetReviewRequest request,
            DatasetVersionRow snapshot,
            boolean privacyPassed) {
        var evidenceKind = request.getPrivacyEvidence();

        if (!privacyPassed) {
            return null;
        }
        if (evidenceKind == null) {
            throw invalid("通过隐私复核必须显式选择证据类型");
        }
        if (evidenceKind == PrivacyEvidenceKind.OPERATOR_REDACTION) {
            PrivacyEvidenceVO evidence = snapshot.getView().getPrivacyEvidence();

            if (evidence == null || evidence.getKind() != PrivacyEvidenceKind.OPERATOR_REDACTION) {
                throw invalid("该版本没有真实脱敏执行证据，不能仅凭人工结论通过隐私复核");
            }

            return evidenceKind;
        }
        if (!Boolean.TRUE.equals(request.getNoSensitiveFieldsConfirmed())) {
            throw invalid("人工确认无敏感字段必须显式勾选确认标记并提供理由");
        }

        return evidenceKind;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetVersionVO publish(
            String project,
            String dataset,
            String version) {
        access.require(project, Permission.DATASET_WRITE, true);
        var snapshot = requiredVersion(project, dataset, version, true);
        var view = snapshot.getView();

        if (view.getStatus().equals("PUBLISHED")) {
            return view;
        }
        requireComplete(snapshot);
        leakage.requirePublishable(project, snapshot);

        if (!view.getPrivacyStatus().equals("PASSED")
                || !view.getLeakageStatus().equals("PASSED")) {
            throw conflict("隐私复核与防泄漏校验均通过后才能发布");
        }
        if (view.getPrivacyEvidence() == null) {
            throw conflict("隐私复核状态为通过但缺少脱敏执行证据或人工确认记录，不能发布");
        }
        if (view.getSampleCount()
                        != view.getSplits().values().stream().mapToLong(Long::longValue).sum()
                || snapshot.getStorageUri() == null
                || !snapshot.getStorageUri().startsWith("s3://")) {
            throw conflict("版本元数据不完整");
        }

        var hash = fingerprint.calculate(project, version);

        if (!hash.equals(view.getContentHash())) {
            throw conflict("导入后的版本目录与内容指纹不一致");
        }
        store.requirePrivateVersionedBucket();
        datasets.publish(project, version, hash);
        datasets.advanceFeedbackBranch(project, dataset, version);
        datasets.touch(project, dataset);
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "DATASET_VERSION_PUBLISHED",
                version);

        return requiredVersion(project, dataset, version, false).getView();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public DatasetDiffVO diff(
            String project,
            String dataset,
            String from,
            String to) {
        access.require(project, Permission.PROJECT_READ);
        requireComplete(requiredVersion(project, dataset, from, false));
        requireComplete(requiredVersion(project, dataset, to, false));

        return DatasetConverter.diff(datasets.diff(project, from, to));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public List<DatasetRefVO> refs(String project, String dataset) {
        access.require(project, Permission.PROJECT_READ);
        requiredDataset(project, dataset);

        return DatasetConverter.refs(datasets.refs(project, dataset));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetRefVO ref(
            String project,
            String dataset,
            String kind,
            DatasetRefRequest request) {
        access.require(project, Permission.DATASET_WRITE, true);

        if (!List.of("BRANCH", "TAG").contains(kind)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "引用类型不合法");
        }

        var target = requiredVersion(project, dataset, request.getVersionId(), false);

        if (!target.getView().getStatus().equals("PUBLISHED")) {
            throw conflict("引用只能指向本数据集已发布版本");
        }

        var existing =
                DatasetConverter.refs(datasets.refs(project, dataset)).stream()
                        .filter(
                                value ->
                                        value.getKind().equals(kind)
                                                && value.getName().equals(request.getName()))
                        .findFirst();

        if (existing.isPresent()) {
            if (existing.get().getVersionId().equals(request.getVersionId())) {
                return existing.get();
            }
            if (kind.equals("TAG")
                    || !Objects.equals(
                            existing.get().getVersionId(), request.getExpectedVersionId())) {
                throw conflict("标签不能改指向，移动分支必须匹配原版本");
            }
        } else if (request.getExpectedVersionId() != null) {
            throw conflict("引用不存在或已经改变");
        }

        var reference =
                DatasetRefEntity.builder()
                        .projectId(project)
                        .datasetId(dataset)
                        .kind(kind)
                        .name(request.getName())
                        .versionId(request.getVersionId())
                        .build();

        if (existing.isPresent()) {
            datasets.updateRef(project, reference);
        } else {
            datasets.insertRef(project, reference);
        }
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "DATASET_" + kind + "_BOUND",
                target.getView().getId());

        return new DatasetRefVO(request.getName(), kind, request.getVersionId());
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public void rejectMutation(
            String project,
            String dataset,
            String version) {
        access.require(project, Permission.DATASET_WRITE);
        requiredVersion(project, dataset, version, false);
        throw conflict("版本样本不能原地覆盖或删除，请通过导入生成新版本");
    }

    /**
     * 校验真实导入完成，不接受其他任务或半成品作为版本。
     *
     * @param snapshot 当前版本。
     */
    private void requireComplete(DatasetVersionRow snapshot) {
        if (!snapshot.getView().isImportComplete()
                || snapshot.getView().getSampleCount() == 0
                || snapshot.getImportTaskId() == null
                || TaskConverter.row(
                                tasks.find(
                                        snapshot.getProjectId(), snapshot.getImportTaskId(), false))
                        .filter(task -> task.getView().getStatus() == TaskStatus.SUCCEEDED)
                        .isEmpty()) {
            throw conflict("版本导入尚未完整成功");
        }
    }

    /**
     * 绑定项目的数据集查找。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 真实资产。
     */
    private DatasetVO requiredDataset(String project, String dataset) {
        return DatasetConverter.view(datasets.find(project, dataset))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集不存在"));
    }

    /**
     * 绑定项目、数据集与版本的查找。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param lock 是否锁定。
     * @return 真实版本。
     */
    private DatasetVersionRow requiredVersion(
            String project,
            String dataset,
            String version,
            boolean lock) {
        return DatasetConverter.row(datasets.version(project, dataset, version, lock))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集版本不存在"));
    }

    /**
     * 创建安全的状态冲突。
     *
     * @param message 安全说明。
     * @return 领域错误。
     */
    private HubException conflict(String message) {
        return new HubException(ErrorCode.CONFLICT, message);
    }

    /**
     * 创建可读的请求参数错误，映射为 422。
     *
     * @param message 安全说明。
     * @return 领域错误。
     */
    private HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_ARGUMENT, message);
    }
}
