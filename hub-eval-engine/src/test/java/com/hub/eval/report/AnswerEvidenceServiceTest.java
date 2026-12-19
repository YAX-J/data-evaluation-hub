package com.hub.eval.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.report.AnswerReviewRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.eval.config.EvalProjectPermissionResolver;
import com.hub.eval.controller.sut.AnswerEvidenceController;
import com.hub.eval.mapper.report.AnswerReviewStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.infra.security.AuthorizationProperties;
import jakarta.validation.Validation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 单题授权、证据展示和拒答人工复核的边界。 */
class AnswerEvidenceServiceTest {

    /** 任务范围。 */
    private final EvaluationStore evaluations = mock(EvaluationStore.class);

    /** 模拟记录仓库。 */
    private final AnswerReviewStore store = mock(AnswerReviewStore.class);

    /** 冻结样本接口。 */
    private final ControlPlaneClient control = mock(ControlPlaneClient.class);

    /** JSON 测试编码。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 被测服务。 */
    private final AnswerEvidenceService service = new AnswerEvidenceService(
            evaluations, store, control, new AuthorizationProperties(), json);

    /** 已经认证的会话。 */
    private final MockHttpServletRequest http = new MockHttpServletRequest();

    /** 构造只关联一个版本的父任务和一个冻结问题。 */
    @BeforeEach
    void prepare() {
        http.setAttribute("hub.authorizedProject", "p");
        http.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);
        http.setAttribute("hub.subject", "real");
        http.addHeader("Cookie", "fixture");
        var request = new EvalRunRequest();
        request.setSuiteId("suite");
        request.setSutIds(List.of("sut"));
        when(evaluations.run("p", "task")).thenReturn(new EvalRunSnapshot("task", request, "hash",
                Map.of("sut", "child"), OffsetDateTime.now()));
        when(evaluations.suite("p", "suite")).thenReturn(new EvalSuiteVO("suite", "test", "dataset", "v1",
                List.of("metric"), Map.of(), OffsetDateTime.now()));
        var source = DatasetSampleVO.builder().id("q").payload(Map.of("prompt", "问题", "private", "hidden",
                "gold", Map.of("answerable", true, "sources", List.of(Map.of("id", 20.0,
                        "quotes", List.of("证据")))))).build();
        when(control.reportSamples(any(), eq("fixture"), eq("p"),
                eq(new EvalSourceSamplesRequest("dataset", "v1", List.of("q"))))).thenReturn(List.of(source));
    }

    /**
     * 对照双版本导出，验证接口保留原始编号、评分与来源，不在历史任务中写入。
     *
     * @throws Exception 归档缺失或接口异常。
     */
    @Test
    @EnabledIfSystemProperty(named = "stellar.evidenceRoot", matches = ".+")
    void replaysBothArchivedVersions() throws Exception {
        var root = Path.of(System.getProperty("stellar.evidenceRoot"));
        var type = new TypeReference<Map<String, Object>>() {};
        var sources = new HashMap<String, DatasetSampleVO>();
        for (String line : Files.readAllLines(root.resolve("prepare/dataset.jsonl"))) {
            var payload = json.readValue(line, type);
            var id = payload.get("id").toString();
            sources.put(id, DatasetSampleVO.builder().id(id).payload(payload).build());
        }
        assertThat(sources).hasSize(16);
        var mvc = MockMvcBuilders.standaloneSetup(new AnswerEvidenceController(service)).build();
        for (String version : List.of("baseline", "candidate")) {
            var pending = new HashMap<>(sources);
            for (String line : Files.readAllLines(root.resolve(version).resolve("predictions.jsonl"))) {
                var item = json.readTree(line);
                String id = item.required("sampleId").asText();
                var source = pending.remove(id);
                assertThat(source).isNotNull();
                when(control.reportSamples(any(), eq("fixture"), eq("p"),
                        eq(new EvalSourceSamplesRequest("dataset", "v1", List.of(id))))).thenReturn(List.of(source));
                when(store.observation("p", "task", "sut", id)).thenReturn(json.writeValueAsString(Map.of(
                        "sample_id", id, "dataset_version_id", "v1", "target_id", "sut",
                        "prediction_json", item.required("prediction").toString(), "revision", 1,
                        "scores", item.required("scores"), "reasons", item.required("reasons"))));
                var result = mvc.perform(get("/api/v1/projects/p/evaluations/task/evidence")
                                .param("sutId", "sut").param("sampleId", id).header("Cookie", "fixture")
                                .requestAttr("hub.authorizedProject", "p")
                                .requestAttr("hub.authorizedPermission", Permission.PROJECT_READ))
                        .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                        .andReturn().getResponse();
                var response = json.readTree(result.getContentAsByteArray());
                var output = item.required("prediction").required("output");
                assertThat(response.required("answer")).isEqualTo(output.required("answer"));
                assertThat(response.required("reasons")).isEqualTo(item.required("reasons"));
                assertThat(response.required("scores").size()).isEqualTo(2);
                item.required("scores").fields().forEachRemaining(score -> assertThat(
                        response.required("scores").required(score.getKey()).asDouble()).isEqualTo(score.getValue().asDouble()));
                var citations = output.required("citations");
                assertThat(response.required("citations").size()).isEqualTo(citations.size());
                for (int i = 0; i < citations.size(); i++) {
                    assertThat(response.get("citations").get(i).get("snippet")).isEqualTo(citations.get(i).get("snippet"));
                }
                var gold = json.valueToTree(source.getPayload()).required("gold");
                assertThat(response.required("answerable")).isEqualTo(gold.required("answerable"));
                assertThat(response.required("sources").size()).isEqualTo(gold.required("sources").size());
                assertThat(response.required("absentTitles").size()).isEqualTo(gold.path("absentTitles").size());
                assertThat(response.has("usage")).isFalse();
            }
            assertThat(pending).isEmpty();
        }
    }

    /**
     * POST 路由绑定幂等键和意见，禁止代理缓存响应。
     *
     * @throws Exception 控制器调用失败。
     */
    @Test
    void acceptsReviewViaHttp() throws Exception {
        observe("stop", "片段", "");
        var review = opinion(service.evidence("p", "task", "sut", "q", http).getAnswerFingerprint());
        var key = UUID.randomUUID();
        MockMvcBuilders.standaloneSetup(new AnswerEvidenceController(service)).build()
                .perform(post("/api/v1/projects/p/evaluations/task/evidence/reviews")
                        .param("sutId", "sut").param("sampleId", "q").header("Cookie", "fixture")
                        .requestAttr("hub.authorizedProject", "p").requestAttr("hub.subject", "real")
                        .requestAttr("hub.authorizedPermission", Permission.ARENA_REVIEW)
                        .header("Idempotency-Key", key.toString()).contentType("application/json")
                        .content(json.writeValueAsBytes(review)))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(store).append("p", "task", "sut", "q", 2, "real", key, review);
    }

    /** 路由精确匹配，拒绝伪造项目、普通读者写入和未注册的版本。 */
    @Test
    void enforcesProjectAndReviewer() {
        var resolver = new EvalProjectPermissionResolver();
        String path = "/api/v1/projects/p/evaluations/task/evidence";
        assertThat(resolver.resolve("GET", path)).isEqualTo(Permission.PROJECT_READ);
        assertThat(resolver.resolve("POST", path + "/reviews")).isEqualTo(Permission.ARENA_REVIEW);
        assertThat(resolver.resolve("POST", path + "/reviews/extra")).isEqualTo(Permission.EVAL_WRITE);
        assertThatThrownBy(() -> service.evidence("other", "task", "sut", "q", http)).isInstanceOf(HubException.class);
        assertThatThrownBy(() -> submit(new AnswerReviewRequest())).isInstanceOf(HubException.class);
        verifyNoInteractions(evaluations);
        assertThatThrownBy(() -> service.evidence("p", "task", "other", "q", http)).isInstanceOf(HubException.class);
        http.setAttribute("hub.authorizedPermission", Permission.ARENA_REVIEW);
        http.removeAttribute("hub.subject");
        http.addHeader("hub.subject", "forged");
        assertThatThrownBy(() -> submit(new AnswerReviewRequest())).isInstanceOf(HubException.class);
        verifyNoInteractions(store, control);
    }

    /** 空候选保留编号，片段变更使旧指纹失效，额外字段不会进入响应。 */
    @Test
    void projectsOrderedEvidenceAndRejectsChangedSnippets() {
        observe("stop", "证据", "");
        var evidence = service.evidence("p", "task", "sut", "q", http);
        assertThat(evidence.getCitations()).hasSize(2);
        assertThat(evidence.getCitations().getLast().getSnippet()).isEqualTo("证据");
        assertThat(evidence.getSources().getFirst().getId()).isEqualTo("20");
        assertThat(evidence.getScores()).containsEntry("metric", 0.0);
        assertThat(json.valueToTree(evidence).toString()).doesNotContain("hidden");
        var review = opinion(evidence.getAnswerFingerprint());
        review.setContainsFacts(false);
        assertThatThrownBy(() -> submit(review)).hasMessageContaining("仅拒答");
        review.setContainsFacts(null);
        observe("stop", "不同片段", "");
        assertThatThrownBy(() -> submit(review)).hasMessageContaining("答案已变化");
    }

    /** 未明确核对夹带事实时不可提交，夹带事实不能标为正确，意见绑定服务端身份。 */
    @Test
    void requiresExplicitRefusalDecision() {
        observe("refused", "片段", "");
        var review = opinion(service.evidence("p", "task", "sut", "q", http).getAnswerFingerprint());
        assertThatThrownBy(() -> submit(review)).hasMessageContaining("夹带事实");
        review.setContainsFacts(true);
        assertThatThrownBy(() -> submit(review)).hasMessageContaining("不可判为正确");
        review.setContainsFacts(false);
        submit(review);
        verify(store).append(eq("p"), eq("task"), eq("sut"), eq("q"), eq(2), eq("real"), any(), eq(review));
    }

    /**
     * 重放沙箱只存 text 的历史断点，验证页面接口返回原文，且轨迹、计量和跟踪信息不进入正文。
     *
     * @throws Exception 控制器请求或响应解析失败。
     */
    @Test
    void displaysAgentTextWithoutExposingTraceAndRejectsStaleReview() throws Exception {
        String answer = "{\n  \"city\": \"Beijing\", \"temp_c\": -1.2\n}";
        observeAgent(Map.of("text", answer, "llmCalls", 2, "usage", Map.of("totalTokens", 404)));
        var response = MockMvcBuilders.standaloneSetup(new AnswerEvidenceController(service)).build()
                .perform(get("/api/v1/projects/p/evaluations/task/evidence")
                        .param("sutId", "sut").param("sampleId", "q").header("Cookie", "fixture")
                        .requestAttr("hub.authorizedProject", "p")
                        .requestAttr("hub.authorizedPermission", Permission.PROJECT_READ))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
        var evidence = json.readTree(response.getContentAsByteArray());
        assertThat(evidence.required("answer").textValue()).isEqualTo(answer);
        assertThat(evidence.toString()).doesNotContain("hidden", "llmCalls", "totalTokens", "trace");
        var review = opinion(evidence.required("answerFingerprint").textValue());
        submit(review);
        observeAgent(Map.of("text", "新回答"));
        assertThatThrownBy(() -> submit(review)).hasMessageContaining("答案已变化");
    }

    /** 同时存在两个字段时保留原问答正文和复核指纹，空白正文才回退到有效文本。 */
    @Test
    void preservesExplicitAnswerAndItsReviewIdentity() {
        observeAgent(Map.of("answer", "原文"));
        var original = service.evidence("p", "task", "sut", "q", http);
        observeAgent(Map.of("answer", "原文", "text", "其他文本"));
        var current = service.evidence("p", "task", "sut", "q", http);
        assertThat(current.getAnswer()).isEqualTo("原文");
        assertThat(current.getAnswerFingerprint()).isEqualTo(original.getAnswerFingerprint());
        observeAgent(Map.of("answer", "  ", "text", " 回答\n"));
        assertThat(service.evidence("p", "task", "sut", "q", http).getAnswer()).isEqualTo(" 回答\n");
    }

    /** 工具调用、空值、空白和结构化对象都不构成可复核的最终回答。 */
    @Test
    void rejectsTraceOnlyAndMalformedAnswers() {
        for (var output : List.of(Map.of(), Map.of("text", json.nullNode()), Map.of("text", "\n "),
                Map.of("text", Map.of("secret", "hidden")), Map.of("text", 1))) {
            observeAgent(output);
            var evidence = service.evidence("p", "task", "sut", "q", http);
            assertThat(evidence.getAnswer()).isEmpty();
            var review = opinion(evidence.getAnswerFingerprint());
            assertThatThrownBy(() -> submit(review)).hasMessageContaining("没有回答");
            http.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);
        }
    }

    /**
     * 模拟已经保存工具轨迹的沙箱断点。
     *
     * @param output 待投影的预测输出。
     */
    private void observeAgent(Map<?, ?> output) {
        var prediction = json.valueToTree(Map.of("output", output, "trace", List.of(Map.of("name", "hidden"))));
        when(store.observation("p", "task", "sut", "q")).thenReturn(json.valueToTree(Map.of(
                "sample_id", "q", "dataset_version_id", "v1", "target_id", "sut",
                "prediction_json", prediction.toString(), "revision", 2)).toString());
    }

    /** 失败调用不允许复核，不回显上游任意错误正文。 */
    @Test
    void isolatesCallFailure() {
        observe("refused", "片段", "hidden error");
        var evidence = service.evidence("p", "task", "sut", "q", http);
        assertThat(evidence.getErrorCode()).isEqualTo("INFERENCE_ERROR");
        var review = opinion(evidence.getAnswerFingerprint());
        assertThatThrownBy(() -> submit(review)).hasMessageContaining("调用失败");
    }

    /** 非法指纹、空意见、超长意见和未定义结论都不允许进入服务。 */
    @Test
    void validatesRequestBoundaries() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new AnswerReviewRequest())).hasSize(3);
            var request = opinion("a".repeat(64));
            request.setComment("文".repeat(1000));
            assertThat(validator.validate(request)).isEmpty();
            request.setComment("文".repeat(1001));
            request.setVerdict("OK");
            request.setAnswerFingerprint("a".repeat(63));
            assertThat(validator.validate(request)).hasSize(3);
            request.setComment(" ");
            assertThat(validator.validate(request)).hasSize(3);
        }
    }

    /**
     * 设置一条内部断点。
     *
     * @param reason 作答状态。
     * @param snippet 引用片段。
     * @param error 错误码。
     */
    private void observe(String reason, String snippet, String error) {
        String prediction = json.valueToTree(Map.of("output", Map.of("answer", "正文 [2]", "doneReason", reason,
                "secret", "hidden", "citations", List.of(1, Map.of("snippet", snippet, "postId", 20))))).toString();
        when(store.observation("p", "task", "sut", "q")).thenReturn(json.valueToTree(Map.of(
                "sample_id", "q", "dataset_version_id", "v1", "target_id", "sut", "prediction_json", prediction,
                "revision", 2, "scores", Map.of("metric", 0), "error_code", error)).toString());
    }

    /**
     * 切换到评审上下文。
     *
     * @param fingerprint 当前指纹。
     * @return 构造意见。
     */
    private AnswerReviewRequest opinion(String fingerprint) {
        http.setAttribute("hub.authorizedPermission", Permission.ARENA_REVIEW);
        var review = new AnswerReviewRequest();
        review.setAnswerFingerprint(fingerprint);
        review.setVerdict("CORRECT");
        review.setComment("核对通过");
        return review;
    }

    /**
     * 以当前会话提交。
     *
     * @param review 复核意见。
     */
    private void submit(AnswerReviewRequest review) {
        service.review("p", "task", "sut", "q", http, UUID.randomUUID(), review);
    }
}
