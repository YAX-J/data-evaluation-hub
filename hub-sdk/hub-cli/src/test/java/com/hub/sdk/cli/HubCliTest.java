package com.hub.sdk.cli;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 通过真实命令解析及模拟网关验证 CI 退出码、输出和凭证边界。 */
class HubCliTest {

    /** 被测门禁路径。 */
    private static final String GATE = "/api/v1/projects/p/gates/policy/evaluate";

    /** 每个场景的回环网关。 */
    private WireMockServer gateway;

    /** 命令标准输出。 */
    private final StringWriter stdout = new StringWriter();

    /** 命令安全诊断。 */
    private final StringWriter stderr = new StringWriter();

    /** 启动独占测试网关。 */
    @BeforeEach
    void start() {
        gateway = new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort());
        gateway.start();
    }

    /** 释放测试网关。 */
    @AfterEach
    void stop() {
        gateway.stop();
    }

    /**
     * 验证明确判定和无法确认判定的进程退出码。
     *
     * @param verdict 真实门禁状态。
     * @param expected CLI 退出码。
     */
    @ParameterizedTest
    @CsvSource({"PASS,0", "FAIL,1", "WARN,2"})
    void mapsGateStatusToExitCode(String verdict, int expected) {
        gateway.stubFor(post(urlEqualTo(GATE)).willReturn(okJson("""
                {"id":"run","policyId":"policy","taskId":"eval",
                 "commitSha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","status":"%s","evaluatedAt":"2026-12-08T00:00:00Z",
                 "reasons":[],"badcaseSampleIds":[],"ruleResults":[{"ruleId":"one","metric":"metric|fixed",
                  "status":"%s","reason":"RESULT","currentValue":0.2,"baselineValue":0.8}]}
                """.formatted(verdict, verdict))));
        assertEquals(expected, run("gate", "check", "--project", "p", "--policy", "policy", "--task", "eval",
                "--commit-sha", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "--idempotency-key", "fixture"));
        assertTrue(stdout.toString().contains("| metric\\|fixed | " + verdict + " |"));
        gateway.verify(postRequestedFor(urlEqualTo(GATE))
                .withHeader("Cookie", equalTo("HUB_SESSION=fixture-session"))
                .withHeader("X-XSRF-TOKEN", equalTo("fixture-csrf"))
                .withHeader("Idempotency-Key", equalTo("fixture"))
                .withRequestBody(containing("\"commitSha\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"")));
    }

    /** 缺少提交或收到其他提交的历史 PASS 时不能放行。 */
    @Test
    void rejectsMissingOrMismatchedRelease() {
        gateway.stubFor(post(urlEqualTo(GATE)).willReturn(okJson("""
                {"id":"run","policyId":"policy","taskId":"eval","status":"PASS",
                 "commitSha":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}
                """)));
        assertEquals(2, run("gate", "check", "--project", "p", "--policy", "policy", "--task", "eval"));
        assertEquals(2, run("gate", "check", "--project", "p", "--policy", "policy",
                "--task", "eval", "--commit-sha", "a".repeat(40)));
    }

    /** 远程失败及非法参数都产生错误退出而不把远程正文写入诊断。 */
    @Test
    void reportsInfrastructureAndUsageErrorsAsTwo() {
        gateway.stubFor(post(urlEqualTo(GATE)).willReturn(aResponse().withStatus(503).withBody("""
                {"code":"SERVICE_UNAVAILABLE","message":"private response content"}
                """)));
        assertEquals(2, run("--project", "p", "gate", "check", "--policy", "policy", "--task", "eval", "--commit-sha", "a".repeat(40)));
        assertTrue(stderr.toString().contains("SERVICE_UNAVAILABLE"));
        assertFalse(stderr.toString().contains("private response content"));
        assertEquals(2, run("gate", "check", "--task", "eval", "--commit-sha", "a".repeat(40)));
    }

    /**
     * 执行独立的真实 Picocli 命令。
     *
     * @param args CLI 参数。
     * @return 退出码。
     */
    private int run(String... args) {
        var env = Map.of("HUB_ENDPOINT", "http://127.0.0.1:" + gateway.port(),
                "HUB_SESSION", "fixture-session", "HUB_CSRF_TOKEN", "fixture-csrf");
        return HubCli.commandLine(env::get).setOut(new PrintWriter(stdout, true))
                .setErr(new PrintWriter(stderr, true)).execute(args);
    }
}
