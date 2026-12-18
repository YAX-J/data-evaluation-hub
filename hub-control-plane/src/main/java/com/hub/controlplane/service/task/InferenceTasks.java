package com.hub.controlplane.service.task;

import com.hub.controlplane.converter.credential.CredentialConverter;
import com.hub.controlplane.mapper.credential.CredentialMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.credential.CredentialCipher;
import com.hub.controlplane.service.credential.CredentialService;
import com.hub.controlplane.service.dataset.DatasetGovernanceService;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.dto.sut.InferenceSubmission;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.enums.CredentialKind;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.task.TaskRunVO;
import java.util.LinkedHashMap;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 为评测推理绑定发布快照、调用身份和当前租约。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class InferenceTasks {

    /** 推理任务的受控载荷类型。 */
    private static final String KIND = "sut-inference-v1";

    /** 项目授权。 */
    private final ProjectAccessService access;

    /** 当前任务与配额服务。 */
    private final TaskService tasks;

    /** 发布和防泄漏门禁。 */
    private final DatasetGovernanceService datasets;

    /** 可授权读取不可变快照的真实样本。 */
    private final DatasetSampleReader samples;

    /** 仅校验引用和使用权限的公共凭证业务。 */
    private final CredentialService credentials;

    /** 当前项目成员权限。 */
    private final ProjectMapper projects;

    /** 内部只读密文。 */
    private final CredentialMapper vault;

    /** 凭证解密器。 */
    private final CredentialCipher cipher;

    /**
     * 以真实用户权限提交推理，冻结发布数据和凭证修订号。
     *
     * @param project 项目。
     * @param key 任务幂等键。
     * @param submission 评测服务绑定的执行信息。
     * @return 真实调度状态。
     */
    @Transactional
    public TaskRunVO submit(String project, String key, InferenceSubmission submission) {
        access.require(project, Permission.EVAL_WRITE, true);
        var run = submission.getRun();
        var dataset = datasets.evaluationReference(
                project, run.getDatasetId(), run.getDatasetVersionId(), Permission.EVAL_WRITE);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("kind", KIND);
        payload.put("targetId", run.getTargetId());
        payload.put("datasetVersionId", dataset.getId());
        payload.put("total", dataset.getSampleCount());
        payload.put("concurrency", run.getConcurrency());
        payload.put("configHash", submission.getConfigHash());
        if (run.getPreviewPercent() != null) {
            payload.put("previewPercent", run.getPreviewPercent());
        }
        if (submission.getSuiteId() != null && submission.getEvalRunId() != null) {
            payload.put("suiteId", submission.getSuiteId());
            payload.put("evalRunId", submission.getEvalRunId());
            if (submission.getSamplePercent() != null && submission.getSamplePercent() < 100) {
                payload.put("previewPercent", submission.getSamplePercent());
            }
        }
        if (submission.getCredentialRef() != null) {
            var credential = credentials.validateReference(project, submission.getCredentialRef());
            if (credential.getKind() == CredentialKind.SECRET) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "推理需要 API_KEY 或 BEARER_TOKEN 凭证");
            }
            payload.put("credentialRef", credential.getId());
            payload.put("credentialRevision", credential.getRevision());
        }
        if (submission.getSuiteId() != null || run.getCommitSha() != null || run.isPerformanceMode()) {
            payload.put("datasetId", run.getDatasetId());
            payload.put("contentHash", dataset.getContentHash());
            payload.put("performanceMode", run.isPerformanceMode());
        }
        if (run.getCommitSha() != null) {
            payload.put("commitSha", run.getCommitSha());
        }
        if (run.getRepeatN() != null) {
            if (run.getRepeatN() < 1 || run.getRepeatN() > 10) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "重复采样次数须在 1 至 10 之间");
            }
            if (run.getRepeatN() > 1) {
                payload.put("repeatN", run.getRepeatN());
            }
        }
        payload.put("tokenBudget", run.getTokenBudget());

        return tasks.submit(project, key, new TaskSubmitRequest(
                TaskType.EVALUATION, run.getName().strip(), payload, 0L, run.getTokenBudget()));
    }

    /**
     * 读取租约绑定的待评测样本，不接受调用方重新选择数据版本。
     *
     * @param project 项目。
     * @param task 任务。
     * @param lease 当前有效租约。
     * @param offset 页起点。
     * @param size 页大小。
     * @return 有界评测样本。
     */
    @Transactional
    public List<DatasetSampleVO> samples(String project, String task, String lease, long offset, int size) {
        var row = require(project, task, lease);
        var values = samples.read(project, (String) row.getPayload().get("datasetVersionId"), offset, size);
        if (values.stream().anyMatch(value -> value.getSplit() != DataSplit.EVAL && value.getSplit() != DataSplit.GOLD)) {
            throw new HubException(ErrorCode.CONFLICT, "推理任务发现无效数据分区");
        }
        return values;
    }

    /**
     * 在租约和专用服务身份验证后恢复指定修订，调用方必须立即擦除返回字节。
     *
     * @param project 项目。
     * @param task 任务。
     * @param lease 当前有效租约。
     * @return 短期内存明文。
     */
    @Transactional
    public byte[] consume(String project, String task, String lease) {
        var row = require(project, task, lease);
        var payload = row.getPayload();
        var role = projects.role(project, row.getCreatedBy());
        if (!(payload.get("credentialRef") instanceof String id)
                || role.isEmpty() || !access.permissions(role.get()).contains(Permission.CREDENTIAL_USE)) {
            throw new HubException(ErrorCode.FORBIDDEN, "任务没有有效凭证授权");
        }
        var credential = vault.find(project, id).map(CredentialConverter::row)
                .filter(value -> value.getMetadata().getStatus() == ManagedStatus.ACTIVE)
                .filter(value -> value.getMetadata().getRevision() == ((Number) payload.get("credentialRevision")).longValue())
                .orElseThrow(() -> new HubException(ErrorCode.CONFLICT, "任务凭证已不可用或版本已改变"));
        return cipher.decryptForInference(project, id, credential.getEncrypted());
    }

    /**
     * 统一校验当前任务执行权。
     *
     * @param project 项目。
     * @param task 任务。
     * @param lease 当前租约。
     * @return 已授权的任务。
     */
    private TaskRow require(String project, String task, String lease) {
        var row = tasks.requireLease(project, task, lease);
        if (row.getView().getType() != TaskType.EVALUATION || !KIND.equals(row.getPayload().get("kind"))) {
            throw new HubException(ErrorCode.FORBIDDEN, "任务未绑定评测推理");
        }
        return row;
    }
}
