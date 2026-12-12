package com.hub.controlplane.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.entity.dataset.DatasetEntity;
import com.hub.controlplane.entity.dataset.DatasetVersionEntity;
import com.hub.controlplane.entity.task.TaskEntity;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.dataset.DatasetImportService;
import com.hub.controlplane.service.dataset.DatasetImportTransactions;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.dataset.EvaluationFeedbackService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.report.EvalFeedbackTransfer;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.report.FeedbackProgressVO;
import com.hub.core.vo.task.TaskRunVO;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 验证难例回流保留源分区，导入尝试可恢复且不会重复创建。 */
class EvaluationFeedbackServiceTest {

    private final DatasetMapper datasets = mock(DatasetMapper.class);
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final AccountService accounts = mock(AccountService.class);
    private final ProjectAccessService access = mock(ProjectAccessService.class);
    private final TaskRunVO task = TaskRunVO.builder().id("import").build();

    /** 准备同项目已发布来源、目标草稿和原始导入任务。 */
    @BeforeEach
    void prepare() {
        when(accounts.current()).thenReturn(UserAccount.builder().id("actor").build());
        when(datasets.find("p", "target")).thenReturn(Optional.of(
                DatasetEntity.builder().id("target").modality("TEXT").build()));
        when(datasets.version("p", "source", "v1", false)).thenReturn(Optional.of(DatasetVersionEntity.builder()
                .id("v1").version("first").createdAt(OffsetDateTime.now()).privacyStatus("PASSED")
                .leakageStatus("PASSED").parents("[]").modality("TEXT").status("PUBLISHED").evalCount(1).build()));
        when(datasets.version("p", "target", "v2", false)).thenReturn(Optional.of(DatasetVersionEntity.builder()
                .id("v2").version("second").createdAt(OffsetDateTime.now()).privacyStatus("PENDING")
                .leakageStatus("PENDING").parents("[\"v1\"]").modality("TEXT").status("DRAFT").build()));
        when(tasks.find("p", "import", false)).thenReturn(Optional.of(TaskEntity.builder()
                .type("DATASET_IMPORT").status("QUEUED").checkpoint("{}").payload("{\"versionId\":\"v2\"}").build()));
    }

    /** 通过真实序列化和导入转换确认保留样本、分区与错误标签，并阻止训练样本混入。 */
    @Test
    void preservesSampleIdentityAndEvaluationSplit() {
        var reader = mock(DatasetSampleReader.class);
        var importer = mock(DatasetImportService.class);
        var converter = new DatasetSampleConverter();
        var service = new EvaluationFeedbackService(access, accounts, datasets, tasks, reader, converter, importer);
        var sample = new DatasetSampleVO("example", Modality.TEXT, DataSplit.GOLD,
                Map.of("prompt", "问题", "reference", "答案"), List.of());
        when(reader.readById("p", "v1", List.of("example"))).thenReturn(List.of(sample));
        var transfer = new EvalFeedbackTransfer("run", "source", "v1", "target", Map.of("example", List.of("REFUSAL")));
        when(importer.uploadFeedback(eq("p"), any(), any(), any(), eq(transfer))).thenAnswer(call -> {
            var line = new String((byte[]) call.getArgument(3), StandardCharsets.UTF_8);
            var restored = converter.convert(converter.parse(line), call.getArgument(2), Modality.TEXT, 1);
            assertEquals(sample.getId(), restored.getId());
            assertEquals(sample.getPayload(), restored.getPayload());
            assertEquals(DataSplit.GOLD, restored.getSplit());
            assertEquals(List.of("badcase:REFUSAL", "eval-task:run"), restored.getTags());
            return task;
        });
        assertEquals("v2", service.feedback("p", "key", transfer).getId());
        sample.setSplit(DataSplit.TRAIN);
        assertThrows(HubException.class, () -> service.feedback("p", "another", transfer));
    }

    /**
     * 新键仅可重试失败或取消的样本，同键重放直接复用原任务。
     *
     * @param status 前次导入状态。
     */
    @ParameterizedTest
    @EnumSource(TaskStatus.class)
    void retriesOnlyFailedOrCancelledAttempts(TaskStatus status) {
        var service = mock(TaskService.class);
        var transactions = new DatasetImportTransactions(service, tasks, datasets, mock(ProjectMapper.class),
                access, accounts, null, null, null);
        var options = new DatasetImportRequest("retry", DataSplit.EVAL, null, null);
        var samples = List.of("example");
        var previous = new FeedbackProgressVO();
        previous.setImportStatus(status);
        when(datasets.feedbackProgress("p", "run", Map.of("example", ""))).thenReturn(List.of(previous));
        when(service.submit(eq("p"), any(), any())).thenReturn(task);
        var replay = new TaskSubmitRequest(TaskType.DATASET_IMPORT, "import", Map.of("versionId", "unused"), 1L, 0L);
        assertEquals(task, transactions.enqueue("p", "target", "original", replay, options, samples));
        verify(datasets, never()).insertDraft(any(), any());
        var next = new TaskSubmitRequest(TaskType.DATASET_IMPORT, "import", Map.of("versionId", "v2",
                "feedbackSourceVersion", "v1", "feedbackSourceDataset", "source", "feedbackRunId", "run",
                "feedbackTags", List.of("REFUSAL")), 1L, 0L);
        if (status == TaskStatus.FAILED || status == TaskStatus.CANCELLED) {
            assertEquals(task, transactions.enqueue("p", "target", "retry", next, options, samples));
            verify(datasets).insertFeedbackSamples("p", "v2", samples);
        } else {
            assertThrows(HubException.class, () -> transactions.enqueue("p", "target", "retry", next, options, samples));
            verify(datasets, never()).insertFeedbackSamples(any(), any(), any());
        }
    }
}
