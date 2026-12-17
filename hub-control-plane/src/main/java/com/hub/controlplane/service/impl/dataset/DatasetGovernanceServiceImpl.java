package com.hub.controlplane.service.impl.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.dataset.DatasetGovernanceConverter;
import com.hub.controlplane.entity.dataset.DatasetReferenceEntity;
import com.hub.controlplane.entity.dataset.SharingRequestEntity;
import com.hub.controlplane.mapper.dataset.DatasetGovernanceMapper;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.dataset.DatasetGovernanceService;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.dataset.DatasetVersionService;
import com.hub.controlplane.service.dataset.LeakageScanService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.dto.dataset.DatasetReferenceRequest;
import com.hub.core.dto.dataset.SharingDecisionRequest;
import com.hub.core.dto.dataset.SharingRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetReferenceVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.dataset.LineageGraphVO;
import com.hub.core.vo.dataset.SharedDatasetVO;
import com.hub.core.vo.dataset.SharingRequestVO;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 版本范围审批、完整血缘与跨项目只读访问；不开放源项目通用读取权限。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class DatasetGovernanceServiceImpl implements DatasetGovernanceService {

    /** 每个入口均验证目标或源项目权限。 */
    private final ProjectAccessService access;

    /** 请求真实主体。 */
    private final AccountService accounts;

    /** 实际数据集与版本。 */
    private final DatasetMapper datasets;

    /** 控制面共享与图谱数据访问。 */
    private final DatasetGovernanceMapper governance;

    /** 本服务血缘规则。 */
    private final DatasetVersionService versions;

    /** 套件绑定前再检查当前训练基线。 */
    private final LeakageScanService leakage;

    /** 审计记录。 */
    private final ProjectMapper projects;

    /** 经过只读授权后读取固定对象版本。 */
    private final DatasetSampleReader reader;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LineageGraphVO lineage(
            String project,
            String dataset,
            String version,
            String direction) {
        access.require(project, Permission.PROJECT_READ);
        requiredDataset(project, dataset);

        if (!List.of("UPSTREAM", "DOWNSTREAM", "BOTH").contains(direction)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "血缘查询方向不合法");
        }
        if (version != null) {
            requiredVersion(project, dataset, version);
        }

        var nodes =
                DatasetGovernanceConverter.nodes(
                        governance.nodes(
                                project,
                                dataset,
                                version,
                                !direction.equals("DOWNSTREAM"),
                                !direction.equals("UPSTREAM")));
        var edges =
                DatasetGovernanceConverter.edges(
                        governance.edges(
                                project,
                                dataset,
                                version,
                                !direction.equals("DOWNSTREAM"),
                                !direction.equals("UPSTREAM")));
        versions.validateGraph(edges);

        return new LineageGraphVO(nodes, edges);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public SharingRequestVO request(
            String project,
            String dataset,
            String key,
            SharingRequest request) {
        access.require(project, Permission.DATASET_WRITE, true);
        var asset = requiredDataset(project, dataset);
        requireShareable(requiredVersion(project, dataset, request.getVersionId()));
        String id = submissionId(project, dataset, key);
        var existing =
                DatasetGovernanceConverter.request(governance.findRequest(project, dataset, id));

        if (existing.isPresent()) {
            var prior = existing.get();

            if (!prior.getVersionId().equals(request.getVersionId())
                    || !prior.getTargetVisibility().equals(request.getTargetVisibility())
                    || !prior.getReason().equals(request.getReason())) {
                throw conflict("同一提交键的共享申请不一致");
            }

            return prior;
        }

        String current = asset.getVisibility();
        String target = request.getTargetVisibility();

        if (!(current.equals("PRIVATE") && target.equals("SHARED")
                || current.equals("SHARED") && List.of("SHARED", "PUBLIC").contains(target)
                || current.equals("PUBLIC") && target.equals("PUBLIC"))) {
            throw conflict("可见性须按 PRIVATE、SHARED、PUBLIC 顺序审批");
        }
        governance.insertRequest(
                project,
                SharingRequestEntity.builder()
                        .id(id)
                        .projectId(project)
                        .datasetId(dataset)
                        .versionId(request.getVersionId())
                        .targetVisibility(request.getTargetVisibility())
                        .expectedVisibility(current)
                        .requestedBy(accounts.current().getId())
                        .reason(request.getReason())
                        .build());
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "DATASET_SHARING_REQUESTED",
                id);

        return DatasetGovernanceConverter.request(governance.findRequest(project, dataset, id))
                .orElseThrow();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public List<SharingRequestVO> requests(String project, String dataset) {
        access.require(project, Permission.PROJECT_READ);
        requiredDataset(project, dataset);

        return DatasetGovernanceConverter.requests(governance.requests(project, dataset));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public SharingRequestVO decide(
            String project,
            String dataset,
            String id,
            SharingDecisionRequest decision) {
        access.require(project, Permission.PROJECT_MANAGE, true);
        var asset = requiredDataset(project, dataset);
        var request =
                DatasetGovernanceConverter.request(governance.findRequest(project, dataset, id))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "共享申请不存在"));
        String targetStatus = decision.getApproved() ? "APPROVED" : "REJECTED";

        if (!request.getStatus().equals("PENDING")) {
            if (request.getStatus().equals(targetStatus)
                    && governance.decisionMatches(project, id, decision.getReason())) {
                return request;
            }
            throw conflict("共享申请已经审批结束");
        }
        if (decision.getApproved()) {
            requireShareable(requiredVersion(project, dataset, request.getVersionId()));

            if (!asset.getVisibility().equals(request.getExpectedVisibility())) {
                throw conflict("资产可见性已变化，请重新申请");
            }
        }
        governance.decide(
                project,
                request.getId(),
                accounts.current().getId(),
                targetStatus,
                decision.getReason());

        if (decision.getApproved()) {
            governance.approveVisibility(project, dataset, request.getTargetVisibility());
            governance.grantVersion(project, dataset, request.getVersionId(), request.getId());
        }
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "DATASET_SHARING_" + targetStatus,
                id);

        return DatasetGovernanceConverter.request(governance.findRequest(project, dataset, id))
                .orElseThrow();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public void revoke(String project, String dataset) {
        access.require(project, Permission.PROJECT_MANAGE, true);
        var asset = requiredDataset(project, dataset);

        if (!asset.getVisibility().equals("PRIVATE")) {
            governance.revoke(project, dataset);
            governance.inactivateVersions(project, dataset);
            projects.audit(
                    project,
                    UUID.randomUUID().toString(),
                    accounts.current().getId(),
                    "DATASET_SHARING_REVOKED",
                    dataset);
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<SharedDatasetVO> catalog(
            String project,
            String query,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        String term = Objects.requireNonNullElse(query, "");

        if (term.length() > 200) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "关键词过长");
        }

        return new PageVO<>(
                DatasetGovernanceConverter.catalog(
                        governance.catalog(project, term, size, ((long) page - 1) * size)),
                governance.catalogCount(project, term),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public DatasetReferenceVO reference(
            String project,
            String key,
            DatasetReferenceRequest request) {
        access.require(project, Permission.DATASET_WRITE, true);

        if (project.equals(request.getSourceProjectId())) {
            throw conflict("本项目版本不需要跨项目引用");
        }

        String id = submissionId(project, "reference", key);
        var keyed = DatasetGovernanceConverter.reference(governance.findReferenceKey(project, id));

        if (keyed.isPresent()
                && (!keyed.get().getSourceProjectId().equals(request.getSourceProjectId())
                        || !keyed.get().getSourceDatasetId().equals(request.getSourceDatasetId())
                        || !keyed.get()
                                .getSourceVersionId()
                                .equals(request.getSourceVersionId()))) {
            throw conflict("同一提交键的只读引用不一致");
        }
        DatasetGovernanceConverter.shared(
                        governance.shared(
                                request.getSourceProjectId(),
                                request.getSourceDatasetId(),
                                request.getSourceVersionId()))
                .orElseThrow(() -> new HubException(ErrorCode.FORBIDDEN, "源版本未共享或审批已撤回"));
        var sourceVersion =
                requiredVersion(
                        request.getSourceProjectId(),
                        request.getSourceDatasetId(),
                        request.getSourceVersionId());

        if (sourceVersion.getView().getPrivacyEvidence() == null) {
            throw new HubException(ErrorCode.PRIVACY_EVIDENCE_REQUIRED, "源版本缺少隐私证据，请由源项目管理员补录历史隐私确认或发布新版本");
        }
        var existing =
                DatasetGovernanceConverter.reference(
                        governance.findReferenceBySource(
                                project,
                                request.getSourceProjectId(),
                                request.getSourceDatasetId(),
                                request.getSourceVersionId()));

        if (existing.isPresent()) {
            governance.bindReferenceKey(project, id, existing.get().getId());
            return existing.get();
        }
        governance.insertReference(
                project,
                DatasetReferenceEntity.builder()
                        .id(id)
                        .projectId(project)
                        .sourceProjectId(request.getSourceProjectId())
                        .sourceDatasetId(request.getSourceDatasetId())
                        .sourceVersionId(request.getSourceVersionId())
                        .createdBy(accounts.current().getId())
                        .build());
        governance.bindReferenceKey(project, id, id);
        projects.audit(
                project,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "DATASET_READONLY_REFERENCE_CREATED",
                id);

        return DatasetGovernanceConverter.reference(
                        governance.findReferenceBySource(
                                project,
                                request.getSourceProjectId(),
                                request.getSourceDatasetId(),
                                request.getSourceVersionId()))
                .orElseThrow();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<DatasetReferenceVO> references(
            String project,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        return new PageVO<>(
                DatasetGovernanceConverter.references(
                        governance.references(project, size, ((long) page - 1) * size)),
                governance.referenceCount(project),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public SharedDatasetVO referenced(String project, String id) {
        access.require(project, Permission.PROJECT_READ);
        return resolve(project, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public PageVO<DatasetSampleVO> referencedSamples(
            String project,
            String id,
            int page,
            int size) {
        access.require(project, Permission.PROJECT_READ);
        var source = resolve(project, id);

        return new PageVO<>(
                reader.read(
                        source.getSourceProjectId(),
                        source.getVersionId(),
                        ((long) page - 1) * size,
                        size),
                source.getSampleCount(),
                page,
                size);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public DatasetVersionVO evaluationReference(
            String project,
            String dataset,
            String version,
            Permission permission) {
        if (permission != Permission.EVAL_WRITE && permission != Permission.GATE_WRITE) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "只能校验评测或门禁引用");
        }
        access.require(project, permission);
        return verifiedVersion(project, dataset, version);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public void verifyGateDataset(String project, TaskRow task) {
        var payload = task.getPayload();
        if (!project.equals(task.getProjectId()) || !"sut-inference-v1".equals(payload.get("kind"))
                || !(payload.get("datasetId") instanceof String dataset)
                || !(payload.get("datasetVersionId") instanceof String version)
                || payload.containsKey("previewPercent")) {
            throw conflict("门禁需要同项目全量评测的数据版本证据");
        }
        var snapshot = verifiedVersion(project, dataset, version);
        var checkpoint = task.getView().getCheckpoint();
        if (!snapshot.getContentHash().equals(payload.get("contentHash"))
                || checkpoint == null || !(checkpoint.get("total") instanceof Number total)
                || total.longValue() != snapshot.getSampleCount()) {
            throw conflict("全量评测样本数或数据指纹与发布快照不一致");
        }
    }

    /**
     * 发起评测和门禁判定使用同一套发布与扫描规则。
     *
     * @param project 已授权项目。
     * @param dataset 数据集。
     * @param version 不可变版本。
     * @return 当前仍合格的数据快照。
     */
    private DatasetVersionVO verifiedVersion(String project, String dataset, String version) {
        var snapshot = requiredVersion(project, dataset, version);
        LeakageScanServiceImpl.requireEvaluationOnly(snapshot);
        requireShareable(snapshot);
        leakage.requirePublishable(project, snapshot);

        return snapshot.getView();
    }

    /**
     * 经目标项目授权后只解析明确批准的源版本，禁止源项目通用查询。
     *
     * @param project 目标项目。
     * @param id 引用。
     * @return 可共享快照。
     */
    private SharedDatasetVO resolve(String project, String id) {
        var reference =
                DatasetGovernanceConverter.reference(governance.findReference(project, id))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "只读引用不存在"));
        var shared = DatasetGovernanceConverter.shared(
                        governance.shared(
                                reference.getSourceProjectId(),
                                reference.getSourceDatasetId(),
                                reference.getSourceVersionId()))
                .orElseThrow(() -> new HubException(ErrorCode.FORBIDDEN, "源版本共享已撤回或不可用"));
        requireShareable(requiredVersion(reference.getSourceProjectId(), reference.getSourceDatasetId(),
                reference.getSourceVersionId()));
        return shared;
    }

    /**
     * 根据真实主体和作用域固定提交标识，键不进入日志。
     *
     * @param project 项目。
     * @param scope 接口作用域。
     * @param key 原始幂等键。
     * @return 稳定标识。
     */
    private String submissionId(
            String project,
            String scope,
            String key) {
        if (key.length() > 128) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "提交键过长");
        }
        return TaskRules.digest(
                TaskRules.json(
                        Map.of(
                                "project",
                                project,
                                "scope",
                                scope,
                                "subject",
                                accounts.current().getId(),
                                "key",
                                key)));
    }

    /**
     * 强制固定版本已发布、隐私与防泄漏均通过，并已绑定可核验的脱敏执行证据。
     *
     * <p>V6 数据库触发器只校验状态标志；服务层新增证据检查，形成共享链路的纵深防御。
     *
     * @param snapshot 实际版本。
     */
    private void requireShareable(DatasetVersionRow snapshot) {
        var view = snapshot.getView();

        if (!view.getStatus().equals("PUBLISHED")
                || !view.isImportComplete()
                || !view.getPrivacyStatus().equals("PASSED")) {
            throw new HubException(ErrorCode.DATASET_VERSION_NOT_READY,
                    "只有完成导入、通过隐私审核并已发布的版本才能共享或绑定");
        }
        if (!view.getLeakageStatus().equals("PASSED")) {
            throw new HubException(ErrorCode.LEAKAGE_SCAN_REQUIRED, "版本尚未通过防泄漏扫描");
        }
        if (view.getPrivacyEvidence() == null) {
            throw new HubException(ErrorCode.PRIVACY_EVIDENCE_REQUIRED, "版本缺少隐私证据，请由项目管理员补录历史隐私确认或发布新版本");
        }
    }

    /**
     * 三重归属查找。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @return 真实版本。
     */
    private DatasetVersionRow requiredVersion(
            String project,
            String dataset,
            String version) {
        return DatasetConverter.row(datasets.version(project, dataset, version, false))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集版本不存在"));
    }

    /**
     * 检查资产项目归属。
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
     * 创建安全的状态冲突。
     *
     * @param message 安全说明。
     * @return 领域冲突。
     */
    private HubException conflict(String message) {
        return new HubException(ErrorCode.CONFLICT, message);
    }
}
