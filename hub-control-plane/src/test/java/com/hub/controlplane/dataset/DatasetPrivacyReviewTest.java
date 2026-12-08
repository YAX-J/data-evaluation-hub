package com.hub.controlplane.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.hub.controlplane.entity.dataset.DatasetVersionEntity;
import com.hub.controlplane.entity.task.TaskEntity;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.dataset.DatasetFingerprint;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.dataset.LeakageScanService;
import com.hub.controlplane.service.impl.dataset.DatasetServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.dataset.DatasetReviewRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PrivacyEvidenceKind;
import com.hub.core.exception.HubException;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 验证隐私复核与发布必须绑定真实脱敏执行证据，不能只信任请求体结论。 */
@ExtendWith(MockitoExtension.class)
class DatasetPrivacyReviewTest {

    /** 项目权限替身。 */
    @Mock
    private ProjectAccessService access;

    /** 数据集持久化替身。 */
    @Mock
    private DatasetMapper datasets;

    /** 审计持久化替身。 */
    @Mock
    private ProjectMapper projects;

    /** 当前主体替身。 */
    @Mock
    private AccountService accounts;

    /** 真实任务替身。 */
    @Mock
    private TaskMapper tasks;

    /** 内容指纹替身。 */
    @Mock
    private DatasetFingerprint fingerprint;

    /** 对象存储替身。 */
    @Mock
    private DatasetObjectStore store;

    /** 样本读取替身。 */
    @Mock
    private DatasetSampleReader reader;

    /** 防泄漏发布检查替身。 */
    @Mock
    private LeakageScanService leakage;

    /** 被测数据集服务。 */
    @InjectMocks
    private DatasetServiceImpl service;

    /** 自动脱敏证据尚未派生时，人工声明通过必须被拒绝。 */
    @Test
    void rejectsOperatorEvidenceWithoutDerivedEvidence() {
        stubVersion(draft(null));
        var request = request(PrivacyEvidenceKind.OPERATOR_REDACTION, null);
        var error =
                assertThrows(
                        HubException.class,
                        () -> service.review("p", "d", "v", request));

        assertEquals(ErrorCode.INVALID_ARGUMENT, error.getErrorCode());
        assertTrue(error.getMessage().contains("没有真实脱敏执行证据"));
        verify(datasets, never())
                .reviewStatuses(
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any(),
                        any(),
                        any());
    }

    /** 人工确认证据缺少结构化确认标记时被拒绝。 */
    @Test
    void rejectsManualAttestationWithoutConfirmation() {
        stubVersion(draft(null));
        var request = request(PrivacyEvidenceKind.MANUAL_ATTESTATION, null);
        var error =
                assertThrows(
                        HubException.class,
                        () -> service.review("p", "d", "v", request));

        assertEquals(ErrorCode.INVALID_ARGUMENT, error.getErrorCode());
        assertTrue(error.getMessage().contains("人工确认"));
    }

    /** 人工确认后写入主体、时间与理由，并记录证据绑定审计。 */
    @Test
    void bindsManualAttestationEvidenceAfterConfirmation() {
        var entity = draft(null);
        stubVersion(entity);
        when(accounts.current()).thenReturn(UserAccount.builder().id("u").build());
        when(datasets.version("p", "d", "v", false)).thenReturn(Optional.of(entity));
        var request = request(PrivacyEvidenceKind.MANUAL_ATTESTATION, true);

        service.review("p", "d", "v", request);

        verify(datasets)
                .reviewStatuses(
                        eq("p"),
                        eq("v"),
                        eq("PASSED"),
                        eq("PASSED"),
                        eq("MANUAL_ATTESTATION"),
                        eq("u"),
                        any(OffsetDateTime.class),
                        eq("人工逐条确认无敏感字段"));
        verify(projects)
                .audit(
                        eq("p"),
                        anyString(),
                        eq("u"),
                        eq("DATASET_PRIVACY_EVIDENCE_BOUND_MANUAL_ATTESTATION"),
                        eq("v"));
    }

    /** 已由控制面派生自动证据时，选择算子证据可以通过并保留算子字段。 */
    @Test
    void acceptsDerivedOperatorEvidence() {
        var entity = draft("OPERATOR_REDACTION");
        entity.setPrivacyEvidenceOperator("hub.privacy.redact");
        entity.setPrivacyEvidenceOperatorVersion("1.0.0");
        entity.setPrivacyRedactedCount(3L);
        entity.setPrivacyEvidenceTaskId("pipeline-task");
        entity.setPrivacyVerifiedContentHash("a".repeat(64));
        stubVersion(entity);
        when(accounts.current()).thenReturn(UserAccount.builder().id("u").build());
        when(datasets.version("p", "d", "v", false)).thenReturn(Optional.of(entity));
        var request = request(PrivacyEvidenceKind.OPERATOR_REDACTION, null);

        service.review("p", "d", "v", request);

        verify(datasets)
                .reviewStatuses(
                        eq("p"),
                        eq("v"),
                        eq("PASSED"),
                        eq("PASSED"),
                        eq("OPERATOR_REDACTION"),
                        isNull(),
                        isNull(),
                        eq("人工逐条确认无敏感字段"));
    }

    /** 隐私状态为通过但版本没有任何证据时，发布必须被拒绝。 */
    @Test
    void rejectsPublishWithoutPrivacyEvidence() {
        var entity = draft(null);
        entity.setPrivacyStatus("PASSED");
        entity.setLeakageStatus("PASSED");
        when(datasets.version("p", "d", "v", true)).thenReturn(Optional.of(entity));
        when(tasks.find("p", "task", false)).thenReturn(Optional.of(task()));

        var error =
                assertThrows(
                        HubException.class,
                        () -> service.publish("p", "d", "v"));

        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        assertTrue(error.getMessage().contains("缺少脱敏执行证据"));
    }

    /** 旧标签派生结果没有最终内容证明时，草稿不能按自动证据复核。 */
    @Test
    void rejectsLegacyTagOnlyEvidenceOnDraft() {
        var entity = draft("OPERATOR_REDACTION");
        stubVersion(entity);

        var error = assertThrows(HubException.class,
                () -> service.review("p", "d", "v", request(PrivacyEvidenceKind.OPERATOR_REDACTION, null)));

        assertEquals(ErrorCode.INVALID_ARGUMENT, error.getErrorCode());
    }

    /**
     * 绑定查询替身，模拟已完整导入的真实任务。
     *
     * @param entity 当前版本。
     */
    private void stubVersion(DatasetVersionEntity entity) {
        when(datasets.version("p", "d", "v", true)).thenReturn(Optional.of(entity));
        when(tasks.find("p", "task", false)).thenReturn(Optional.of(task()));
    }

    /**
     * 构造已导入完成的草稿，可带派生出的自动证据种类。
     *
     * @param evidenceKind 已落库的证据种类，空表示没有证据。
     * @return 版本实体。
     */
    private DatasetVersionEntity draft(String evidenceKind) {
        return DatasetVersionEntity.builder()
                .id("v")
                .projectId("p")
                .datasetId("d")
                .version("v1")
                .status("DRAFT")
                .sampleCount(2)
                .evalCount(2)
                .privacyStatus("PENDING")
                .leakageStatus("PENDING")
                .importComplete(true)
                .importTaskId("task")
                .storageUri("s3://bucket/key")
                .schemaJson("{}")
                .modality("TEXT")
                .parents("[]")
                .createdAt(OffsetDateTime.now())
                .privacyEvidenceKind(evidenceKind)
                .build();
    }

    /**
     * 构造已完成导入任务。
     *
     * @return 持久化任务实体。
     */
    private TaskEntity task() {
        return TaskEntity.builder()
                .id("task")
                .projectId("p")
                .createdBy("u")
                .name("导入")
                .type("DATASET_IMPORT")
                .status("SUCCEEDED")
                .payload("{}")
                .checkpoint("{}")
                .build();
    }

    /**
     * 构造审核请求。
     *
     * @param kind 证据种类。
     * @param confirmed 人工确认标记，可为空。
     * @return 审核请求。
     */
    private DatasetReviewRequest request(
            PrivacyEvidenceKind kind,
            Boolean confirmed) {
        return DatasetReviewRequest.builder()
                .privacyPassed(true)
                .privacyEvidence(kind)
                .noSensitiveFieldsConfirmed(confirmed)
                .leakagePassed(true)
                .reason("人工逐条确认无敏感字段")
                .build();
    }
}
