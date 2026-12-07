package com.hub.pipeline.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.pipeline.PipelineCheckpoint;
import com.hub.core.bo.pipeline.PipelineNodeState;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelinePosition;
import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.exception.HubException;
import com.hub.pipeline.converter.pipeline.PipelineConverter;
import com.hub.pipeline.entity.pipeline.PipelineDefinitionEntity;
import com.hub.pipeline.entity.pipeline.PipelineRunEntity;
import com.hub.pipeline.mapper.pipeline.PipelineDefinitionMapper;
import com.hub.pipeline.mapper.pipeline.PipelineRunMapper;
import com.hub.pipeline.service.pipeline.PipelineJson;
import com.hub.pipeline.service.pipeline.PipelineRunTransactions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 提交快照、原键重放、旧代次拒绝及检查点恢复计数的业务不变量。 */
class PipelineSnapshotRecoveryTest {

    /** 当前定义库边界。 */
    private PipelineDefinitionMapper definitions;

    /** 当前运行库边界。 */
    private PipelineRunMapper runs;

    /** 使用真实 JSON 编码验证冻结语义。 */
    private PipelineJson json;

    /** 待验证事务业务。 */
    private PipelineRunTransactions transactions;

    /** 建立仅替代数据库连接的测试边界，其余转换和快照编码使用生产实现。 */
    @BeforeEach
    void setup() {
        definitions = mock(PipelineDefinitionMapper.class);
        runs = mock(PipelineRunMapper.class);
        json = new PipelineJson(new ObjectMapper().findAndRegisterModules());
        transactions = new PipelineRunTransactions(definitions, runs, json);
        when(definitions.find("project", "pipeline", true))
                .thenReturn(Optional.of(PipelineDefinitionEntity.builder().revision(3).build()));
    }

    /** 提交后编辑原始图对象不能改变已经存储的定义快照。 */
    @Test
    void freezesDefinitionBeforeLaterEdits() {
        var definition = definition();
        when(runs.byKey("project", "pipeline", "subject", "key")).thenReturn(Optional.empty());
        when(runs.find(eq("project"), anyString(), eq(false)))
                .thenReturn(Optional.of(PipelineRunEntity.builder().id("persisted").build()));
        transactions.prepare(
                "project",
                "pipeline",
                "subject",
                "key",
                "hash",
                new PipelineSnapshot(definition, Map.of()),
                request(),
                DataSplit.TRAIN);
        var saved = ArgumentCaptor.forClass(PipelineRunEntity.class);
        verify(runs).insert(eq("project"), saved.capture());
        definition.setName("后续编辑");
        definition.getNodes().getFirst().setLabel("后续节点名称");
        var frozen = json.read(saved.getValue().getDefinitionSnapshot(), PipelineSnapshot.class);
        assertEquals("原始图", frozen.getDefinition().getName());
        assertEquals("原始节点", frozen.getDefinition().getNodes().getFirst().getLabel());
    }

    /** 相同主体和键复用原始运行，换输入摘要返回冲突，不重新生成快照。 */
    @Test
    void originalKeyKeepsOriginalRunAndRejectsChangedInput() {
        var prior = PipelineRunEntity.builder().id("original").requestHash("hash").build();
        when(runs.byKey("project", "pipeline", "subject", "key")).thenReturn(Optional.of(prior));
        assertSame(
                prior,
                transactions.prepare(
                        "project",
                        "pipeline",
                        "subject",
                        "key",
                        "hash",
                        new PipelineSnapshot(definition(), Map.of()),
                        request(),
                        DataSplit.TRAIN));
        assertThrows(
                HubException.class,
                () ->
                        transactions.prepare(
                                "project",
                                "pipeline",
                                "subject",
                                "key",
                                "changed",
                                new PipelineSnapshot(definition(), Map.of()),
                                request(),
                                DataSplit.TRAIN));
        verify(runs, never()).insert(anyString(), any(PipelineRunEntity.class));
    }

    /** 重领代次已经前进时，旧实例无法写入目录、身份标记或节点断点。 */
    @Test
    void oldAttemptCannotCommitCheckpoint() {
        var old =
                PipelineRunEntity.builder()
                        .projectId("project")
                        .id("run")
                        .ownerAttempt(1)
                        .status("RUNNING")
                        .build();
        when(runs.find("project", "run", true))
                .thenReturn(
                        Optional.of(
                                PipelineRunEntity.builder()
                                        .ownerAttempt(2)
                                        .status("RUNNING")
                                        .build()));
        assertThrows(
                HubException.class,
                () ->
                        transactions.checkpoint(
                                old,
                                new PipelineCheckpoint(Map.of()),
                                null,
                                "node",
                                List.of(),
                                List.of()));
        verify(runs, never()).save(anyString(), any(PipelineRunEntity.class));
    }

    /** 恢复后的统计保留已提交的数量和耗时，内部最终汇合边界不进入产品节点列表。 */
    @Test
    void restoresRealCheckpointMetrics() {
        var state = new PipelineNodeState(100, 100, 95, 5, 42, 1, "SUCCEEDED");
        var checkpoint = new PipelineCheckpoint(Map.of("node", state, "__output", state));
        var row =
                PipelineRunEntity.builder()
                        .id("run")
                        .definitionSnapshot(
                                json.encode(new PipelineSnapshot(definition(), Map.of())))
                        .requestPayload(json.encode(request()))
                        .checkpoint(json.encode(checkpoint))
                        .status("RUNNING")
                        .progress(90)
                        .build();
        var view = new PipelineConverter(json).run(row);
        assertEquals(1, view.getNodes().size());
        assertEquals(100, view.getNodes().getFirst().getInputCount());
        assertEquals(95, view.getNodes().getFirst().getOutputCount());
        assertEquals(5, view.getNodes().getFirst().getFilteredCount());
        assertEquals(42, view.getNodes().getFirst().getElapsedMillis());
        assertEquals("dataset", view.getDatasetId());
    }

    /**
     * 创建具有合法原修订的固定图。
     *
     * @return 当前定义夹具。
     */
    private PipelineWriteRequest definition() {
        return new PipelineWriteRequest(
                "原始图",
                "",
                List.of(
                        new PipelineNode(
                                "node", "plugin", "原始节点", new PipelinePosition(0, 0), Map.of())),
                List.of(),
                3L);
    }

    /**
     * 创建固定输入及预算。
     *
     * @return 运行输入夹具。
     */
    private PipelineRunRequest request() {
        return new PipelineRunRequest("dataset", "version", 1048576L);
    }
}
