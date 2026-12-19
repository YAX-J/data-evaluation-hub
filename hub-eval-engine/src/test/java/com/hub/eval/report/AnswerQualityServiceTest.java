package com.hub.eval.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.eval.controller.sut.AnswerQualityController;
import com.hub.eval.converter.report.AnswerEvidenceConverter;
import com.hub.eval.mapper.report.AnswerReviewStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.infra.security.AuthorizationProperties;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 质量报告只接受已授权的成功子任务和同一冻结版本的标签。 */
class AnswerQualityServiceTest {

    /** 任务登记。 */
    private final EvaluationStore evaluations = mock(EvaluationStore.class);

    /** 项目断点。 */
    private final AnswerReviewStore store = mock(AnswerReviewStore.class);

    /** 控制面。 */
    private final ControlPlaneClient control = mock(ControlPlaneClient.class);

    /** 序列化配置。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 统计服务。 */
    private final AnswerQualityService service = new AnswerQualityService(
            evaluations, store, control, new AuthorizationProperties(), json);

    /** 测试会话。 */
    private final MockHttpServletRequest http = new MockHttpServletRequest();

    /** 准备唯一成功任务，声明控制面只返回该项目被授权的数据。 */
    @BeforeEach
    void prepare() {
        http.setAttribute("hub.authorizedProject", "p");
        http.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);
        http.addHeader("Cookie", "fixture");
        var request = new EvalRunRequest();
        request.setSuiteId("suite");
        request.setSutIds(List.of("sut"));
        when(evaluations.run("p", "task")).thenReturn(new EvalRunSnapshot("task", request, "hash",
                Map.of("sut", "child"), OffsetDateTime.now()));
        when(evaluations.suite("p", "suite")).thenReturn(new EvalSuiteVO("suite", "test", "dataset", "v1",
                List.of("metric"), Map.of(), OffsetDateTime.now()));
        when(control.completedReportTasks(any(), eq("fixture"), eq("p"),
                eq(new ReportTaskScopeRequest(List.of("child"))))).thenReturn(List.of("child"));
        when(store.count("p", "task", "sut")).thenReturn(4L);
    }

    /**
     * 构造已落库的回答与通过标志。
     *
     * @param id 题号。
     * @param reason 结束原因。
     * @param error 调用错误。
     * @return 内部断点。
     */
    private String row(String id, String reason, String error) {
        return row(id, Map.of("answer", "私有正文", "doneReason", reason), error);
    }

    /**
     * 以指定输出构造内部断点。
     *
     * @param id 题号。
     * @param output 被测输出。
     * @param error 调用错误。
     * @return 内部断点。
     */
    private String row(String id, Map<String, String> output, String error) {
        var prediction = json.valueToTree(Map.of("output", output));
        return json.valueToTree(Map.of("sample_id", id, "sample_hash", "hash-" + id, "target_id", "sut",
                "dataset_version_id", "v1", "eval_task_id", "child", "error_code", error,
                "passed", Map.of("metric", 0, "invalid", 2, "second", 1),
                "prediction_json", prediction.toString())).toString();
    }

    /**
     * 验证分批读取、同指纹最新意见、未知标注以及响应的最小字段。
     *
     * @throws Exception 请求或断点解析失败。
     */
    @Test
    void readsOnlyCurrentAnswerAndKeepsMissingLabelsUnknown() throws Exception {
        var rows = List.of(row("a", "refused", ""), row("b", "stop", ""), row("c", "length", ""),
                row("d", "stop", "TIMEOUT"));
        when(store.observations("p", "task", "sut", 0, 50)).thenReturn(rows);
        var source = DatasetSampleVO.builder().id("a").payload(Map.of("category", "multi",
                "gold", Map.of("answerable", true), "prompt", "私有问题")).build();
        var other = Map.<String, Object>of("category", "非法 标记", "gold", Map.of("answerable", "false"));
        when(control.reportSamples(any(), eq("fixture"), eq("p"),
                eq(new EvalSourceSamplesRequest("dataset", "v1", List.of("a", "b", "c", "d")))))
                .thenReturn(List.of(DatasetSampleVO.builder().id("b").payload(other).build(), source,
                        DatasetSampleVO.builder().id("c").payload(other).build(),
                        DatasetSampleVO.builder().id("d").payload(other).build()));
        var first = json.readTree(rows.getFirst());
        var output = json.readTree(first.get("prediction_json").asText()).get("output");
        var evidence = AnswerEvidenceConverter.convert(json, "p", "task", "sut", source, first, output);
        when(store.latest(eq("p"), eq("task"), eq("sut"), any())).thenAnswer(call -> {
            Map<String, String> fingerprints = call.getArgument(3);
            assertThat(fingerprints).hasSize(4).containsEntry("a", evidence.getAnswerFingerprint());
            return Map.of("a", "INCORRECT", "d", "CORRECT");
        });
        var mvc = MockMvcBuilders.standaloneSetup(new AnswerQualityController(service)).build();
        var result = mvc.perform(get("/api/v1/projects/p/evaluations/task/answer-quality")
                        .param("sutId", "sut").header("Cookie", "fixture")
                        .requestAttr("hub.authorizedProject", "p")
                        .requestAttr("hub.authorizedPermission", Permission.PROJECT_READ))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
        var page = json.readTree(result.getContentAsByteArray());
        assertThat(page.toString()).doesNotContain("私有", "非法", "invalid", "fingerprint");
        assertThat(page.path("total").asInt()).isEqualTo(4);
        var items = page.get("items");
        assertThat(items.get(0).get("verdict").asText()).isEqualTo("INCORRECT");
        assertThat(items.get(0).get("passed").get("metric").booleanValue()).isFalse();
        assertThat(items.get(0).get("passed").get("second").booleanValue()).isTrue();
        assertThat(items.get(0).get("category").asText()).isEqualTo("multi");
        assertThat(items.get(1).path("answerable").asText(null)).isNull();
        assertThat(items.get(3).path("verdict").asText(null)).isNull();
        assertThat(items.findValuesAsText("outcome")).containsExactly("REFUSED", "ANSWERED", "UNKNOWN", "ERROR");
        assertThat(service.quality("p", "task", "sut", 2, 50, http).getItems()).isEmpty();
    }

    /** 统计使用与证据一致的文本回退规则，保留缺失结束状态和调用失败的独立语义。 */
    @Test
    void readsAgentTextAndRequiresExplicitTermination() {
        var ids = List.of("a", "b", "c", "d");
        when(store.observations("p", "task", "sut", 0, 50)).thenReturn(List.of(
                row("a", Map.of("text", "回答", "doneReason", "stop"), ""),
                row("b", Map.of("text", "回答"), ""),
                row("c", Map.of("text", " ", "doneReason", "stop"), ""),
                row("d", Map.of("text", "回答", "doneReason", "stop"), "TIMEOUT")));
        when(control.reportSamples(any(), eq("fixture"), eq("p"),
                eq(new EvalSourceSamplesRequest("dataset", "v1", ids))))
                .thenReturn(ids.stream().map(id -> DatasetSampleVO.builder().id(id).payload(Map.of()).build()).toList());
        var page = service.quality("p", "task", "sut", 1, 50, http);
        assertThat(page.getItems()).extracting(item -> item.getOutcome())
                .containsExactly("ANSWERED", "UNKNOWN", "UNKNOWN", "ERROR");
    }

    /** 越权与未知被测版本不得读取断点。 */
    @Test
    void rejectsForeignProjectAndWrongTarget() {
        assertThatThrownBy(() -> service.quality("other", "task", "sut", 1, 1, http)).isInstanceOf(HubException.class);
        assertThatThrownBy(() -> service.quality("p", "task", "other", 1, 1, http)).isInstanceOf(HubException.class);
        verifyNoInteractions(control, store);
    }

    /** 未完成、重复题号、缺少控制面标注及断点损坏时不输出部分统计。 */
    @Test
    void rejectsIncompleteOrCorruptInputs() {
        var item = row("a", "stop", "");
        when(store.observations("p", "task", "sut", 0, 2)).thenReturn(
                List.of(item), List.of(item, item), List.of(item, row("b", "stop", "")), List.of("{"));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> service.quality("p", "task", "sut", 1, 2, http))
                    .isInstanceOf(HubException.class);
        }
        when(control.completedReportTasks(any(), any(), any(), any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.quality("p", "task", "sut", 2, 50, http))
                .isInstanceOf(HubException.class);
    }
}
