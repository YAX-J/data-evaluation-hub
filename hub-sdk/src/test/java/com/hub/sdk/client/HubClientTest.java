package com.hub.sdk.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.TaskStatus;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 在模拟真实网关上验证 SDK 认证、幂等重试和版本传输。 */
class HubClientTest {

    /** 明确仅用于测试的合法令牌。 */
    private static final String TOKEN = "ci." + "x".repeat(40);

    /** 项目内的评测路径。 */
    private static final String EVAL = "/api/v1/projects/p/evaluations";

    /** 每个用例自己的回环网关。 */
    private WireMockServer gateway;

    /** 为每个测试启动独立的 WireMock。 */
    @BeforeEach
    void start() {
        gateway = new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort());
        gateway.start();
    }

    /** 释放测试端口。 */
    @AfterEach
    void stop() {
        gateway.stop();
    }

    /** API 令牌只发送给交换入口，限流重试保持相同的身份、正文和请求键。 */
    @Test
    void exchangesTokenAndRetriesEvaluationWithSameKey() {
        bootstrap();
        gateway.stubFor(post(urlEqualTo("/api/v1/auth/token/session"))
                .withHeader("Authorization", equalTo("Bearer " + TOKEN))
                .withHeader("Cookie", equalTo("HUB_SESSION=anonymous"))
                .withHeader("X-XSRF-TOKEN", equalTo("initial-csrf"))
                .willReturn(session()));
        gateway.stubFor(post(urlEqualTo(EVAL)).inScenario("evaluate").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "0")).willSetStateTo("ready"));
        gateway.stubFor(post(urlEqualTo(EVAL)).inScenario("evaluate").whenScenarioStateIs("ready")
                .willReturn(okJson("{\"id\":\"run\",\"status\":\"PENDING\"}")));
        gateway.stubFor(get(urlEqualTo(EVAL + "/run")).inScenario("poll").whenScenarioStateIs(STARTED)
                .willReturn(okJson("{\"id\":\"run\",\"status\":\"RUNNING\"}")).willSetStateTo("done"));
        gateway.stubFor(get(urlEqualTo(EVAL + "/run")).inScenario("poll").whenScenarioStateIs("done")
                .willReturn(okJson("{\"id\":\"run\",\"status\":\"SUCCEEDED\"}")));
        gateway.stubFor(get(urlEqualTo(EVAL + "/run/report")).willReturn(okJson("""
                {"taskId":"run","name":"fixture","generatedAt":"2026-12-08T03:04:00Z",
                 "usage":{"currency":"USD","inputTokens":4},
                 "metrics":[{"key":"p95","name":"p95","unit":"ms","higherIsBetter":false,
                             "values":[{"sutId":"sut","sutName":"example","value":4,"ciLow":null,"ciHigh":null}]}]}
                """)));

        var client = builder().apiToken(TOKEN).build();
        var request = new EvalRunRequest();
        request.setName("Fixture");
        request.setSuiteId("suite");
        request.setTokenBudget(100);
        request.setCommitSha("a".repeat(40));
        request.setPerformanceMode(true);
        request.setSutIds(List.of("sut"));
        assertEquals("run", client.startEvaluation("p", request, "single-request").getId());
        assertEquals(TaskStatus.SUCCEEDED,
                client.awaitEvaluation("p", "run", Duration.ofSeconds(5), Duration.ofMillis(10)).getStatus());
        var report = client.getReport("p", "run");
        assertEquals(4, report.getUsage().getInputTokens());
        assertEquals(4.0, report.getMetrics().getFirst().getValues().getFirst().getValue());
        gateway.verify(2, postRequestedFor(urlEqualTo(EVAL)).withHeader("Idempotency-Key", equalTo("single-request"))
                .withHeader("X-XSRF-TOKEN", equalTo("active-csrf"))
                .withHeader("Cookie", equalTo("HUB_SESSION=active"))
                .withHeader("Authorization", absent())
                .withRequestBody(equalToJson("""
                        {"name":"Fixture","suiteId":"suite","sutIds":["sut"],"concurrency":8,"samplingRate":1,
                         "tokenBudget":100,"commitSha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","performanceMode":true}
                        """)));
        gateway.verify(2, getRequestedFor(urlEqualTo(EVAL + "/run")));
    }

    /** 普通账号发送完整登录请求；外部错误、授权凭证和跳转目的地址不进入错误正文。 */
    @Test
    void logsInWithPasswordAndDoesNotFollowRedirect() {
        bootstrap();
        gateway.stubFor(post(urlEqualTo("/api/v1/auth/login"))
                .withRequestBody(equalToJson("{\"username\":\"worker\",\"password\":\"test-private-password\"}"))
                .withHeader("X-XSRF-TOKEN", equalTo("initial-csrf")).willReturn(session()));
        gateway.stubFor(get(urlEqualTo(EVAL + "/run"))
                .willReturn(aResponse().withStatus(302).withHeader("Location", gateway.baseUrl() + "/private")
                        .withBody("never expose this password")));
        var client = builder().login("worker", "test-private-password").build();
        var error = assertThrows(HubClientException.class, () -> client.getEvaluation("p", "run"));
        assertEquals(302, error.getStatus());
        assertFalse(error.getMessage().contains("password"));
        gateway.verify(0, getRequestedFor(urlEqualTo("/private")));
    }

    /**
     * 准确匹配数据集 multipart 字段并拉取同一发布版本的实际样本。
     *
     * @param directory 独占测试目录。
     * @throws Exception 准备文件失败。
     */
    @Test
    void uploadsAndDownloadsVersionWithFixedSession(@TempDir Path directory) throws Exception {
        Path source = directory.resolve("fixture.jsonl");
        Files.writeString(source, "{\"sampleId\":\"seed\"}\n");
        String base = "/api/v1/projects/p/datasets/d";
        gateway.stubFor(post(urlEqualTo(base + "/imports"))
                .withHeader("Content-Type", containing("multipart/form-data; boundary="))
                .withRequestBody(containing("name=\"version\""))
                .withRequestBody(containing("name=\"split\""))
                .withRequestBody(containing("filename=\"upload.jsonl\""))
                .withRequestBody(containing("{\"sampleId\":\"seed\"}"))
                .willReturn(okJson("{\"id\":\"import\",\"status\":\"QUEUED\"}")));
        gateway.stubFor(get(urlEqualTo(base + "/versions/v")).willReturn(okJson("""
                {"id":"v","version":"v1","status":"PUBLISHED","sampleCount":1,"splits":{"EVAL":1},
                 "contentHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "parentVersionIds":[],"createdAt":"2026-12-08T00:00:00Z","privacyStatus":"PASSED",
                 "leakageStatus":"PASSED","importComplete":true}
                """)));
        gateway.stubFor(get(urlEqualTo(base + "/versions/v/samples?page=1&pageSize=20")).willReturn(okJson("""
                {"items":[{"id":"seed","modality":"TEXT","split":"EVAL","payload":{"text":"文本"},"tags":["origin"]}],
                 "total":1,"page":1,"pageSize":20}
                """)));
        var client = builder().session("active", "active-csrf").build();
        var task = client.uploadDataset("p", "d", source, new DatasetImportRequest("v1", DataSplit.EVAL, null, null), "file");
        assertEquals("import", task.getId());
        var out = new ByteArrayOutputStream();
        assertEquals(1, client.downloadDatasetVersion("p", "d", "v", out));
        assertEquals("{\"sampleId\":\"seed\",\"split\":\"EVAL\",\"tags\":[\"origin\"],\"payload\":{\"text\":\"文本\"}}\n",
                out.toString(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> client.getDatasetVersion("../p", "d", "v"));
        gateway.verify(0, getRequestedFor(urlEqualTo("/api/v1/auth/me")));
    }

    /** API 错误只暴露固定状态、错误码和安全请求标识。 */
    @Test
    void retainsOnlySafeErrorMetadata() {
        gateway.stubFor(get(urlEqualTo(EVAL + "/run")).willReturn(aResponse().withStatus(403).withBody("""
                {"code":"FORBIDDEN","message":"PRIVATE_SECRET","requestId":"f4e70201-58e3-4d66-9700-dabba035652b"}
                """)));
        var error = assertThrows(HubClientException.class,
                () -> builder().session("active", null).build().getEvaluation("p", "run"));
        assertEquals(403, error.getStatus());
        assertEquals("FORBIDDEN", error.getCode());
        assertTrue(error.getRequestId().startsWith("f4e7"));
        assertFalse(error.toString().contains("PRIVATE_SECRET"));
    }

    /** 正确拼装套件趋势查询参数并解码时间序列点，同时拒绝非法路径标识。 */
    @Test
    void queriesSuiteTrendsWithOptionalFilters() {
        String path = "/api/v1/projects/p/suites/s1/trends?windowDays=14&performanceOnly=true&sutId=m1&samplingPercent=100";
        gateway.stubFor(get(urlEqualTo(path)).willReturn(okJson("""
                [{"taskId":"t1","sutId":"m1","createdAt":"2026-12-18T00:00:00Z","gateStatus":"PASS",
                  "metric":"exact","value":0.9,"ciLow":0.85,"ciHigh":0.95,"p95":120.5,
                  "costPerPrediction":0.01,"currency":"CNY"}]
                """)));
        var client = builder().session("active", "active-csrf").build();
        var points = client.trends("p", "s1", "m1", 14, true, 100);
        assertEquals(1, points.size());
        assertEquals("t1", points.getFirst().getTaskId());
        assertEquals("PASS", points.getFirst().getGateStatus());
        assertEquals(0.9, points.getFirst().getValue());
        assertThrows(IllegalArgumentException.class, () -> client.trends("p", "../s1", null, 7, false, null));
    }

    /**
     * 构造回环客户端生成器。
     *
     * @return 当前独立网关连接。
     */
    private HubClient.Builder builder() {
        return HubClient.builder(URI.create("http://127.0.0.1:" + gateway.port()));
    }

    /** 设置满足控制面 CSRF 会话初始化的测试响应。 */
    private void bootstrap() {
        gateway.stubFor(get(urlEqualTo("/api/v1/auth/me")).willReturn(aResponse().withStatus(401)
                .withHeader("Set-Cookie", "HUB_SESSION=anonymous; Path=/", "XSRF-TOKEN=initial-csrf; Path=/")));
    }

    /**
     * 模拟成功登录轮换服务器会话。
     *
     * @return 转换后的标准 Cookie 响应。
     */
    private ResponseDefinitionBuilder session() {
        return okJson("{}").withHeader("Set-Cookie", "HUB_SESSION=active; Path=/", "XSRF-TOKEN=active-csrf; Path=/");
    }
}
