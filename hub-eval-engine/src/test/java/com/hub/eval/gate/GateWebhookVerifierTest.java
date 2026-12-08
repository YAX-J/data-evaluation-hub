package com.hub.eval.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证两个 CI 来源的静态绑定、原文签名以及伪造请求拒绝。 */
class GateWebhookVerifierTest {

    /** 独立的测试验签实例。 */
    private final GateWebhookVerifier verifier = new GateWebhookVerifier();

    /** 测试密钥，与部署凭证无关。 */
    private static final String SECRET = "local-gate-verification-secret-012345";

    /** 固定签名时间。 */
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

    /** Jenkins 测试请求路径。 */
    private static final String PATH = "/api/v1/projects/project/gates/policy/webhooks/jenkins/binding";

    /**
     * 验证签名伪造、正文改变、过期时间及越界项目。
     *
     * @param scenario 用例类型。
     * @throws Exception 构造测试签名失败。
     */
    @ParameterizedTest
    @ValueSource(strings = {"signature", "body", "expired", "project", "policy", "provider"})
    void rejectsInvalidJenkinsRequests(String scenario) throws Exception {
        String timestamp = Long.toString(NOW.getEpochSecond() - (scenario.equals("expired") ? 301 : 0));
        byte[] raw = "{\"taskId\":\"task\"}".getBytes(StandardCharsets.UTF_8);
        var request = jenkins(timestamp, raw);
        if (scenario.equals("signature")) {
            request.removeHeader("X-Hub-Signature");
            request.addHeader("X-Hub-Signature", "sha256=invalid");
        }
        byte[] received = scenario.equals("body") ? "{}".getBytes(StandardCharsets.UTF_8) : raw;
        var error = assertThrows(HubException.class, () -> verifier.verify(binding("jenkins", SECRET),
                scenario.equals("provider") ? "gitlab" : "jenkins", scenario.equals("project") ? "foreign" : "project",
                scenario.equals("policy") ? "foreign" : "policy", request, received, NOW));
        assertEquals(ErrorCode.FORBIDDEN, error.getErrorCode());
    }

    /**
     * 验证真实 Jenkins HMAC 与事件 ID。
     *
     * @throws Exception 构造测试签名失败。
     */
    @Test
    void acceptsSignedJenkinsDelivery() throws Exception {
        byte[] raw = "{}".getBytes(StandardCharsets.UTF_8);
        var request = jenkins(Long.toString(NOW.getEpochSecond()), raw);
        assertEquals("delivery", verifier.verify(binding("jenkins", SECRET), "jenkins", "project", "policy",
                request, raw, NOW));
    }

    /**
     * 验证 GitLab 签名模式不会退回静态令牌，并接受正确标准签名。
     *
     * @throws Exception 构造测试签名失败。
     */
    @Test
    void verifiesGitlabSignedAndLegacyModes() throws Exception {
        String time = Long.toString(NOW.getEpochSecond());
        byte[] raw = "{\"taskId\":\"task\"}".getBytes(StandardCharsets.UTF_8);
        var signed = new MockHttpServletRequest();
        signed.addHeader("webhook-id", "delivery");
        signed.addHeader("webhook-timestamp", time);
        String signingToken = "whsec_" + Base64.getEncoder().encodeToString(SECRET.getBytes(StandardCharsets.UTF_8));
        var binding = binding("gitlab", signingToken);
        signed.addHeader("X-Gitlab-Token", signingToken);
        assertThrows(HubException.class,
                () -> verifier.verify(binding, "gitlab", "project", "policy", signed, raw, NOW));
        var signature = mac("delivery." + time + ".", raw);
        signed.addHeader("webhook-signature", "v1,invalid v1," + Base64.getEncoder().encodeToString(signature));
        assertEquals("delivery", verifier.verify(binding, "gitlab", "project", "policy", signed, raw, NOW));
        var legacy = new MockHttpServletRequest();
        legacy.addHeader("X-Gitlab-Event-UUID", "legacy");
        legacy.addHeader("X-Gitlab-Token", SECRET);
        assertEquals("legacy",
                verifier.verify(binding("gitlab", SECRET), "gitlab", "project", "policy", legacy, raw, NOW));
        assertThrows(HubException.class,
                () -> verifier.verify(binding("gitlab", SECRET + "-wrong"), "gitlab", "project", "policy", legacy, raw, NOW));
    }

    /**
     * 构造可信 Jenkins 测试请求。
     *
     * @param timestamp 测试时间。
     * @param raw 请求字节。
     * @return 请求对象。
     * @throws Exception 构造签名失败。
     */
    private MockHttpServletRequest jenkins(String timestamp, byte[] raw) throws Exception {
        var request = new MockHttpServletRequest("POST", PATH);
        request.addHeader("X-Hub-Delivery", "delivery");
        request.addHeader("X-Hub-Timestamp", timestamp);
        request.addHeader("X-Hub-Signature",
                "sha256=" + HexFormat.of().formatHex(mac(timestamp + "\ndelivery\n" + PATH + "\n", raw)));
        return request;
    }

    /**
     * 构造固定授权。
     *
     * @param provider 来源。
     * @param secret 测试密钥。
     * @return 授权配置。
     */
    private GateWebhookProperties.Binding binding(String provider, String secret) {
        var value = new GateWebhookProperties.Binding();
        value.setProvider(provider);
        value.setProjectId("project");
        value.setPolicyId("policy");
        value.setSecret(secret);
        return value;
    }

    /**
     * 签署固定消息用于协议验证。
     *
     * @param prefix 固定协议头。
     * @param raw 正文字节。
     * @return 测试签名。
     * @throws Exception 加密算法不可用。
     */
    private byte[] mac(String prefix, byte[] raw) throws Exception {
        var signer = Mac.getInstance("HmacSHA256");
        signer.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        signer.update(prefix.getBytes(StandardCharsets.UTF_8));
        return signer.doFinal(raw);
    }
}
