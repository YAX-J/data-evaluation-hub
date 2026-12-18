package com.hub.eval.sut;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.exception.SutInvocationException;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import io.grpc.MethodDescriptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.ServerCalls;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.extension.ExtendWith;

/** 使用实际 HTTP 与 gRPC 调用验证传输边界和预测观测。 */
@ExtendWith(OutputCaptureExtension.class)
class SutAdaptersTest {

    /** 独立的本地 HTTP 服务。 */
    @RegisterExtension
    static final WireMockExtension SERVER = WireMockExtension.newInstance()
            .options(options().bindAddress("127.0.0.1").dynamicPort())
            .build();

    /** 安全传输使用的 JSON 配置。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 录制星笺实际 HTTP 请求，评判专用的答案、Schema、来源和证据不得进入请求。 */
    @Test
    void sendsOnlyQuestionAndTopKForStellar() {
        SERVER.stubFor(post(urlEqualTo("/qa")).willReturn(aResponse().withBody("""
                {"data":{"answer":"测试答案"}}
                """)));
        var benchmark = new BenchmarkSamples();
        var sample = sample(Map.of("prompt", "问题", "topK", 5, "reference", Map.of("type", "object"),
                "gold", Map.of("expectedAnswer", "隐藏答案", "sources", List.of(Map.of(
                        "kind", "post", "id", 20, "version", "v1", "quotes", List.of("隐藏原句"))))));
        var input = benchmark.input(benchmark.adapt(sample, "native"), "native");
        assertThat(input.getPayload()).containsOnlyKeys("prompt", "topK");
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var target = config(SERVER.getPort(), "/qa", Map.of("responsePath", "$.data",
                "requestTemplate", Map.of("question", "$.prompt", "topK", "$.topK")));
        rest.predict(input, target);
        SERVER.verify(1, postRequestedFor(urlEqualTo("/qa")).withRequestBody(equalToJson("""
                {"question":"问题","topK":5}
                """, false, false)));
    }

    /** 按 myblog 搜索契约只发送关键词和页大小，只保留有序文章标识。 */
    @Test
    void projectsMyBlogSearchResults() {
        SERVER.stubFor(post(urlEqualTo("/post/search")).willReturn(aResponse().withBody("""
                {"code":200,"data":{"list":[{"postId":9,"username":"作者"},{"postId":"12","summary":"内容"}]}}
                """)));
        var benchmark = new BenchmarkSamples();
        var source = sample(Map.of("prompt", "索引", "topK", 5, "reference", Map.of("12", 1), "notes", "私有"));
        var input = benchmark.input(benchmark.adapt(source, "retrieval"), "retrieval");
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var target = config(SERVER.getPort(), "/post/search", Map.of("responsePath", "$.data.list",
                "responseIdField", "postId", "requestTemplate", Map.of("keyword", "$.prompt", "size", "$.topK")));
        rest.validate(target.getParameters());
        assertThat(rest.predict(input, target).getOutput()).isEqualTo(Map.of("value", List.of(9, "12")));
        SERVER.verify(1, postRequestedFor(urlEqualTo("/post/search")).withRequestBody(equalToJson("""
                {"keyword":"索引","size":5}
                """, false, false)));
        SERVER.stubFor(post(urlEqualTo("/post/search")).willReturn(aResponse().withBody("""
                {"data":{"list":[{"title":"缺失标识"}]}}
                """)));
        assertThatThrownBy(() -> rest.predict(input, target)).isInstanceOf(SutInvocationException.class);
        assertThatThrownBy(() -> rest.validate(Map.of("responseIdField", "$..id", "responsePath", "$.data")))
                .isInstanceOf(HubException.class);
        assertThatThrownBy(() -> rest.validate(Map.of("responseIdField", "postId")))
                .isInstanceOf(HubException.class);
        assertThat(rest.canonicalConfigHash(target)).isNotEqualTo(rest.canonicalConfigHash(config(
                SERVER.getPort(), "/post/search", Map.of("responsePath", "$.data.list",
                        "requestTemplate", Map.of("keyword", "$.prompt", "size", "$.topK")))));
    }

    /** 受限下标路径相对输出对象，未启用映射的同一响应保留原行为和独立缓存指纹。 */
    @Test
    void mapsRestUsageRelativeToOutputOnlyWhenConfigured() {
        SERVER.stubFor(post(urlEqualTo("/counts")).willReturn(aResponse().withBody("""
                {"counts":[99,99],"data":{"counts":[0,5],"details":{"tokens":5}}}
                """)));
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var legacy = config(SERVER.getPort(), "/counts", Map.of("responsePath", "$.data"));
        var enabled = config(SERVER.getPort(), "/counts", Map.of("responsePath", "$.data",
                "usageMapping", Map.of("inputTokens", "$.counts[0]", "outputTokens", "$.counts[1]")));
        rest.validate(enabled.getParameters());
        assertThat(rest.configProperties()).containsKey("usageMapping");
        assertThat(rest.canonicalConfigHash(enabled)).isNotEqualTo(rest.canonicalConfigHash(legacy));
        var request = sample(Map.of("prompt", "question"));
        var old = rest.predict(request, legacy);
        var result = rest.predict(request, enabled);
        assertThat(old.getInputTokens()).isNull();
        assertThat(old.getOutputTokens()).isNull();
        assertThat(old.getUsageComplete()).isNull();
        assertThat(result.getOutput()).isEqualTo(old.getOutput());
        assertThat(result.getInputTokens()).isZero();
        assertThat(result.getOutputTokens()).isEqualTo(5);
        assertThat(result.getUsageComplete()).isTrue();
    }

    /** 登记拒绝空配置、非法路径、未知参数和重复计数。 */
    @Test
    void rejectsInvalidUsageMappings() {
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        for (Object mapping : List.of("wrong", Map.of(), Map.of("inputTokens", "$.in"),
                Map.of("inputTokens", "$.in", "outputTokens", "$.in"),
                Map.of("inputTokens", "$.in", "outputTokens", "$.out", "price", "$.cost"))) {
            assertThatThrownBy(() -> rest.validate(Map.of("usageMapping", mapping))).isInstanceOf(HubException.class);
        }
        for (Object path : List.of("$", "", "$..in", "$.list[*]", "$.a[?(@.b)]", "$." + "a".repeat(511), 1)) {
            var mapping = Map.of("inputTokens", "$.in", "outputTokens", "$.out", "totalTokens", path);
            assertThatThrownBy(() -> rest.validate(Map.of("usageMapping", mapping))).isInstanceOf(HubException.class);
        }
        var nullMapping = new java.util.HashMap<String, Object>();
        nullMapping.put("usageMapping", null);
        assertThatThrownBy(() -> rest.validate(nullMapping)).isInstanceOf(HubException.class);
    }

    /** 缺失、空值、显式部分统计与全部为零必须可区分。 */
    @Test
    void keepsKnownUsageWithoutInferringMissingValues() {
        assertThat(mappedUsage(Map.of()).getUsageComplete()).isFalse();
        var missing = new java.util.HashMap<String, Object>();
        missing.put("in", null);
        missing.put("out", 0);
        missing.put("sum", 10);
        missing.put("complete", true);
        var partial = mappedUsage(Map.of("u", missing));
        assertThat(partial.getInputTokens()).isNull();
        assertThat(partial.getOutputTokens()).isZero();
        assertThat(partial.getUsageComplete()).isFalse();
        for (var usage : List.of(Map.of("in", 4, "out", 2, "sum", 6, "complete", false),
                Map.of("in", 4, "out", 2, "sum", 6), Map.of("in", 4, "out", 2, "complete", true))) {
            var result = mappedUsage(Map.of("u", usage));
            assertThat(result.getInputTokens()).isEqualTo(4L);
            assertThat(result.getOutputTokens()).isEqualTo(2L);
            assertThat(result.getUsageComplete()).isFalse();
        }
        assertThat(mappedUsage(Map.of("u", Map.of("in", 0, "out", 0, "sum", 0, "complete", true)))
                .getUsageComplete()).isTrue();
    }

    /** 异常用量只返回固定错误码，不泄露响应、截断数值或触发重试。 */
    @Test
    void rejectsInvalidUsageWithoutDisclosingResponse() {
        for (var usage : List.of(Map.of("in", -1), Map.of("out", 1.5), Map.of("in", "secret-value"),
                Map.of("in", true), Map.of("out", List.of(1)), Map.of("complete", "true"),
                Map.of("in", java.math.BigInteger.ONE.shiftLeft(63)), Map.of("in", Long.MAX_VALUE, "out", 1),
                Map.of("in", 2, "sum", 1), Map.of("in", 2, "out", 1, "sum", 4))) {
            assertThatThrownBy(() -> mappedUsage(Map.of("u", usage)))
                    .isInstanceOfSatisfying(SutInvocationException.class, error -> {
                        assertThat(error.getReason()).isEqualTo("SUT_INVALID_USAGE");
                        assertThat(error.isRetryable()).isFalse();
                        assertThat(error.getMessage()).doesNotContain("secret-value");
                    });
        }
    }

    /**
     * 通过同一组可选路径解析测试响应。
     *
     * @param output 选定的输出对象。
     * @return 已构建的预测快照。
     */
    private PredictionResult mappedUsage(Map<String, Object> output) {
        var builder = PredictionResult.builder().sampleId("sample").sutVersion("v1").output(output).trace(List.of());
        RestUsageMapping.apply(Map.of("inputTokens", "$.u.in", "outputTokens", "$.u.out",
                "totalTokens", "$.u.sum", "usageComplete", "$.u.complete"), output, builder);
        return builder.build();
    }

    /** 流式模型应使用实际文本帧计算首 Token 与后续生成耗时。 */
    @Test
    void measuresActualStreamingContentAndUsage() {
        SERVER.stubFor(post(urlEqualTo("/v1/chat/completions"))
                .withRequestBody(equalToJson("""
                        {"model":"example","max_tokens":1024,"temperature":0.0,"stream":true,
                        "stream_options":{"include_usage":true},
                        "messages":[{"role":"system","content":"be concise"},{"role":"user","content":"question"}]}
                        """))
                .willReturn(aResponse().withHeader("Content-Type", "text/event-stream")
                        .withFixedDelay(40).withChunkedDribbleDelay(8, 240).withBody("""
                                data: {"choices":[{"delta":{"role":"assistant"}}]}

                                data: {"choices":[{"delta":{"content":"hel"}}]}

                                data: {"choices":[{"delta":{"content":"lo"}}]}

                                data: {"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":2}}

                                data: [DONE]

                                """)));

        var props = properties(SERVER.getPort());
        var model = new OpenAiCompatibleSutAdapter(transport(props), json);
        var sample = sample(Map.of("messages", List.of(Map.of("role", "system", "content", "be concise"),
                Map.of("role", "user", "content", "question"))));
        var prediction = model.predict(sample, config(SERVER.getPort(), "/v1/chat/completions", Map.of("model", "example")));
        assertThat(prediction.getOutput()).containsEntry("text", "hello");
        assertThat(prediction.getInputTokens()).isEqualTo(7);
        assertThat(prediction.getOutputTokens()).isEqualTo(2);
        assertThat(prediction.getTtftMs()).isGreaterThanOrEqualTo(30).isLessThanOrEqualTo(prediction.getLatencyMs());
        assertThat(prediction.getTpotMs()).isGreaterThanOrEqualTo(0);
    }

    /** 429 与 503 均重试，实际退避覆盖 100 和 200 毫秒。 */
    @Test
    void retriesRateLimitAndUnavailableWithoutForwardingHeaders() {
        SERVER.stubFor(post(urlEqualTo("/predict")).inScenario("limited").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(429)).willSetStateTo("unavailable"));
        SERVER.stubFor(post(urlEqualTo("/predict")).inScenario("limited").whenScenarioStateIs("unavailable")
                .willReturn(aResponse().withStatus(503)).willSetStateTo("ok"));
        SERVER.stubFor(post(urlEqualTo("/predict")).inScenario("limited").whenScenarioStateIs("ok")
                .willReturn(aResponse().withBody("{\"answer\":{\"text\":\"ok\"}}")));

        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var result = rest.predict(sample(Map.of("prompt", "question")),
                config(SERVER.getPort(), "/predict", Map.of(
                        "requestTemplate", Map.of("query", "$.prompt"), "responsePath", "$.answer")));

        assertThat(result.getLatencyMs()).isGreaterThanOrEqualTo(285);
        assertThat(result.getOutput()).containsEntry("text", "ok");
        SERVER.verify(3, postRequestedFor(urlEqualTo("/predict")).withHeader("Authorization", absent())
                .withRequestBody(equalToJson("{\"query\":\"question\"}")));
    }

    /** 只有显式 RAW 的 REST 版本发送原样凭证，旧配置仍发送标准 Bearer。 */
    @Test
    void selectsAuthorizationFormatForEachRestVersion() throws Exception {
        String token = "fixture-token";
        URI endpoint = URI.create("http://127.0.0.1:" + SERVER.getPort() + "/auth");
        SERVER.stubFor(post(urlEqualTo("/auth")).willReturn(aResponse().withBody("""
                {"data":{"answer":"ok","citations":[]}}
                """)));
        // 将 TLS 和目标地址策略替换为固定测试地址，其余 HTTP 传输使用真实 WireMock。
        var policy = mock(SutEndpointPolicy.class);
        when(policy.resolve(endpoint, false, true)).thenReturn(List.of(InetAddress.getByName("127.0.0.1")));
        var rest = new HttpRestSutAdapter(new SutHttpTransport(policy, json, Optional.empty()), json);
        var request = sample(Map.of("prompt", "问答验收"));
        var raw = new SutConfig("project", "raw-version", endpoint, "credential",
                Map.of("authorizationMode", "RAW", "requestTemplate", Map.of("question", "$.prompt"),
                        "responsePath", "$.data"));
        var bearer = new SutConfig("project", "default-version", endpoint, "credential", Map.of());

        assertThat(rest.predict(request, raw, () -> token.getBytes(StandardCharsets.US_ASCII)).getOutput())
                .containsEntry("answer", "ok").containsKey("citations");
        rest.predict(request, bearer, () -> token.getBytes(StandardCharsets.US_ASCII));

        SERVER.verify(1, postRequestedFor(urlEqualTo("/auth")).withHeader("Authorization", equalTo(token))
                .withRequestBody(equalToJson("{\"question\":\"问答验收\"}")));
        SERVER.verify(1, postRequestedFor(urlEqualTo("/auth")).withHeader("Authorization", equalTo("Bearer " + token)));
        assertThatThrownBy(() -> rest.validate(Map.of("authorizationMode", "CUSTOM"))).isInstanceOf(HubException.class);
        var agentAdapter = new AgentTraceSutAdapter(rest);
        agentAdapter.validate(Map.of("authorizationMode", "RAW"));
        assertThatThrownBy(() -> agentAdapter.validate(Map.of("authorizationMode", "CUSTOM")))
                .isInstanceOf(HubException.class);
    }

    /** 解析错误、凭证反射和被拒绝的跳转不输出下游敏感正文。 */
    @Test
    void hidesDownstreamBodyAndReflectedCredential(CapturedOutput output) {
        String marker = "fixture-credential-do-not-log";
        SERVER.stubFor(post(urlEqualTo("/bad")).willReturn(aResponse().withBody("invalid " + marker)));
        SERVER.stubFor(post(urlEqualTo("/redirect")).willReturn(aResponse().withStatus(302)
                .withHeader("Location", "/blocked")));
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var input = sample(Map.of("prompt", "test"));

        assertThatThrownBy(() -> rest.predict(input, config(SERVER.getPort(), "/bad", Map.of())))
                .isInstanceOf(SutInvocationException.class).hasNoCause().hasMessageNotContaining(marker);
        assertThatThrownBy(() -> rest.predict(input, config(SERVER.getPort(), "/redirect", Map.of())))
                .isInstanceOf(SutInvocationException.class);
        assertThatThrownBy(() -> SutHttpTransport.rejectEcho(marker, marker.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                .isInstanceOf(SutInvocationException.class).hasNoCause().hasMessageNotContaining(marker);
        assertThat(output.getAll()).doesNotContain(marker);
        SERVER.verify(0, postRequestedFor(urlEqualTo("/blocked")));
    }

    /** 集成顶部工具调用轨迹和检索上下文字段。 */
    @Test
    void preservesAgentTraceAndRetrievedContexts() {
        SERVER.stubFor(post(urlEqualTo("/agent")).willReturn(aResponse().withBody("""
                {"answer":{"text":"ok"},"tool_calls":[{"name":"retrieve"}],"retrieved_contexts":["ctx"]}
                """)));
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var result = new AgentTraceSutAdapter(rest).predict(sample(Map.of("prompt", "question")),
                config(SERVER.getPort(), "/agent", Map.of("responsePath", "$.answer")));
        assertThat(result.getTrace()).containsExactly(Map.of("name", "retrieve"));
        assertThat(result.getOutput()).containsEntry("retrieved_contexts", List.of("ctx"));

        SERVER.stubFor(post(urlEqualTo("/agent-metered")).willReturn(aResponse().withBody("""
                {"output":{"text":"solved"},"trace":[{"name":"lookup","arguments":{"id":1}}],
                 "usage":{"inputTokens":18,"outputTokens":7,"totalTokens":25,"usageComplete":true}}
                """)));
        var meteredConfig = config(SERVER.getPort(), "/agent-metered", Map.of(
                "usageMapping", Map.of(
                        "inputTokens", "$.usage.inputTokens",
                        "outputTokens", "$.usage.outputTokens",
                        "totalTokens", "$.usage.totalTokens",
                        "usageComplete", "$.usage.usageComplete")));
        var agentAdapter = new AgentTraceSutAdapter(rest);
        agentAdapter.validate(meteredConfig.getParameters());
        var metered = agentAdapter.predict(sample(Map.of("prompt", "question")), meteredConfig);
        assertThat(metered.getInputTokens()).isEqualTo(18L);
        assertThat(metered.getOutputTokens()).isEqualTo(7L);
        assertThat(metered.getUsageComplete()).isTrue();
        assertThat(metered.getTrace()).hasSize(1);
    }

    /** 流式与非流式 OpenAI 兼容协议均解析 reasoning_content、tool_calls、思考 Token 与结构化 Schema。 */
    @Test
    void parsesReasoningContentToolCallsAndStructuredFormatInOpenAiAdapter() {
        String sseBody = String.join(
                "\n\n",
                "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先分析\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"问题，调用工具\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\","
                        + "\"type\":\"function\",\"function\":{\"name\":\"search\",\"arguments\":\"{\\\"q\\\":\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,"
                        + "\"function\":{\"arguments\":\"\\\"hub\\\"}\"}}]}}]}",
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":15,\"completion_tokens\":20,"
                        + "\"completion_tokens_details\":{\"reasoning_tokens\":12}}}",
                "data: [DONE]") + "\n\n";
        SERVER.stubFor(post(urlEqualTo("/v1/reasoning-stream")).willReturn(
                aResponse().withHeader("Content-Type", "text/event-stream").withBody(sseBody)));

        var adapter = new OpenAiCompatibleSutAdapter(transport(properties(SERVER.getPort())), json);
        var streamResult = adapter.predict(
                sample(Map.of("prompt", "查询 Hub")),
                config(SERVER.getPort(), "/v1/reasoning-stream", Map.of("model", "deepseek-r1")));
        assertThat(streamResult.getOutput())
                .containsEntry("text", "")
                .containsEntry("reasoning", "先分析问题，调用工具")
                .containsEntry("reasoningTokens", 12L)
                .containsEntry("answerTokens", 8L);
        assertThat(streamResult.getTrace()).hasSize(1);
        assertThat(streamResult.getTrace().getFirst())
                .containsEntry("id", "call_1")
                .containsEntry("name", "search")
                .containsEntry("arguments", "{\"q\":\"hub\"}");

        SERVER.stubFor(post(urlEqualTo("/v1/structured"))
                .withRequestBody(equalToJson("""
                        {"model":"gpt-4o","max_tokens":512,"temperature":0.0,"stream":false,
                         "messages":[{"role":"user","content":"输出结构"}],
                         "response_format":{"type":"json_schema","json_schema":{"name":"ans","schema":{"type":"object"}}},
                         "tools":[{"type":"function","function":{"name":"ping"}}]}
                        """))
                .willReturn(aResponse().withBody("""
                        {"choices":[{"message":{"reasoning_content":"思考完成","content":"{\\"ok\\":true}"}}],
                         "usage":{"prompt_tokens":10,"completion_tokens":9,"completion_tokens_details":{"reasoning_tokens":4}}}
                        """)));
        var structuredCfg = config(SERVER.getPort(), "/v1/structured", Map.of(
                "model", "gpt-4o",
                "maxTokens", 512,
                "stream", false,
                "responseFormat", "json_schema",
                "responseSchema", Map.of("name", "ans", "schema", Map.of("type", "object")),
                "tools", List.of(Map.of("type", "function", "function", Map.of("name", "ping")))));
        adapter.validate(structuredCfg.getParameters());
        var structured = adapter.predict(sample(Map.of("prompt", "输出结构")), structuredCfg);
        assertThat(structured.getOutput())
                .containsEntry("text", "{\"ok\":true}")
                .containsEntry("reasoning", "思考完成")
                .containsEntry("reasoningTokens", 4L)
                .containsEntry("answerTokens", 5L);

        assertThatThrownBy(() -> adapter.validate(Map.of("model", "gpt-4o", "responseFormat", "json_schema")))
                .isInstanceOf(HubException.class);
    }

    /** Starter 的标准结果保留实际 Token、延迟观测和 Agent 轨迹。 */
    @Test
    void decodesSdkTargetObservations() {
        SERVER.stubFor(post(urlEqualTo("/hub-sdk/v1/target/predict"))
                .withRequestBody(equalToJson("{\"query\":\"question\"}"))
                .willReturn(aResponse().withBody("""
                        {"output":{"text":"answer"},"trace":[{"tool":"lookup"}],
                         "inputTokens":3,"outputTokens":2,"ttftMs":1,"tpotMs":0.5}
                        """)));
        var rest = new HttpRestSutAdapter(transport(properties(SERVER.getPort())), json);
        var adapter = new SdkTargetSutAdapter(rest, json);
        var result = adapter.predict(sample(Map.of("prompt", "question")),
                config(SERVER.getPort(), "/hub-sdk/v1/target/predict",
                        Map.of("requestTemplate", Map.of("query", "$.prompt"))));
        assertThat(result.getOutput()).containsEntry("text", "answer");
        assertThat(result.getTrace()).containsExactly(Map.of("tool", "lookup"));
        assertThat(result.getInputTokens()).isEqualTo(3);
        assertThat(result.getOutputTokens()).isEqualTo(2);
        assertThat(result.getTtftMs()).isEqualTo(1);
        assertThat(result.getTpotMs()).isEqualTo(0.5);
    }

    /** 私网、元数据地址与凭证在明文链路上的使用均受限。 */
    @Test
    void enforcesEndpointAndCredentialBoundaries() {
        var props = properties(SERVER.getPort());
        var policy = new SutEndpointPolicy(props);
        assertThatThrownBy(() -> new SutEndpointPolicy(new SutExecutionProperties())
                .resolve(URI.create("https://127.0.0.1"), false, false)).isInstanceOf(HubException.class);
        assertThatThrownBy(() -> policy.resolve(URI.create("https://169.254.169.254"), false, false))
                .isInstanceOf(HubException.class);
        assertThatThrownBy(() -> policy.resolve(URI.create("//127.0.0.1"), false, false))
                .isInstanceOf(HubException.class);
        assertThatThrownBy(() -> policy.resolve(config(SERVER.getPort(), "", Map.of()).getEndpoint(), false, true))
                .isInstanceOf(HubException.class);
        assertThatThrownBy(() -> policy.requireCredentialDestination(
                new SutConfig("project", "v1", URI.create("https://example.invalid"), "credential", Map.of())))
                .isInstanceOf(HubException.class);
    }

    /** 通用一元 gRPC 适配器使用固定方法名与 protobuf Struct 传输。 */
    @Test
    void invokesGrpcUnaryAndMapsResponse() throws Exception {
        var marshaller = new MethodDescriptor.Marshaller<Struct>() {

            /** {@inheritDoc} */
            @Override
            public InputStream stream(Struct value) {
                return value.toByteString().newInput();
            }

            /** {@inheritDoc} */
            @Override
            public Struct parse(InputStream stream) {
                try {
                    return Struct.parseFrom(stream);
                } catch (java.io.IOException exception) {
                    throw new IllegalArgumentException(exception);
                }
            }
        };
        var method = MethodDescriptor.<Struct, Struct>newBuilder()
                .setType(MethodDescriptor.MethodType.UNARY).setFullMethodName("fixtures.Predict/Call")
                .setRequestMarshaller(marshaller).setResponseMarshaller(marshaller).build();
        var service = ServerServiceDefinition.builder("fixtures.Predict")
                .addMethod(method, ServerCalls.asyncUnaryCall((request, observer) -> {
                    observer.onNext(Struct.newBuilder().putFields("prediction", Value.newBuilder()
                            .setStringValue(request.getFieldsOrThrow("prompt").getStringValue()).build()).build());
                    observer.onCompleted();
                })).build();
        var server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                .addService(service).build().start();
        try {
            var props = new SutExecutionProperties();
            var endpoint = URI.create("grpc://127.0.0.1:" + server.getPort());
            props.setPrivateOrigins(Set.of(endpoint.toString()));
            var adapter = new GrpcSutAdapter(new SutEndpointPolicy(props), json, Optional.empty());
            var config = new SutConfig("project", "v1", endpoint, null,
                    Map.of("method", "fixtures.Predict/Call", "responsePath", "$.prediction"));
            assertThat(adapter.predict(sample(Map.of("prompt", "question")), config).getOutput())
                    .containsEntry("value", "question");
        } finally {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    /**
     * 为隔离测试启用一个指定回环服务。
     *
     * @param port 模拟服务端口。
     * @return 运行配置。
     */
    private SutExecutionProperties properties(int port) {
        var props = new SutExecutionProperties();
        props.setPrivateOrigins(Set.of("http://127.0.0.1:" + port));
        return props;
    }

    /**
     * 创建模拟服务使用的受限传输。
     *
     * @param props 运行策略配置。
     * @return 实际 HTTP 传输。
     */
    private SutHttpTransport transport(SutExecutionProperties props) {
        return new SutHttpTransport(new SutEndpointPolicy(props), json, Optional.empty());
    }

    /**
     * 创建固定被测版本。
     *
     * @param port 模拟服务端口。
     * @param path 调用路径。
     * @param parameters 运行参数。
     * @return 被测版本。
     */
    private SutConfig config(int port, String path, Map<String, Object> parameters) {
        return new SutConfig("project", "v1", URI.create("http://127.0.0.1:" + port + path), null, parameters);
    }

    /**
     * 创建测试用评测样本。
     *
     * @param payload 样本内容。
     * @return 不可变样本。
     */
    private DataSample sample(Map<String, Object> payload) {
        return new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), payload);
    }
}
