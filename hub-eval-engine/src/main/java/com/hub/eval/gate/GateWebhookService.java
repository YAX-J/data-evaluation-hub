package com.hub.eval.gate;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.gate.GateWebhookVO;
import com.hub.eval.mapper.gate.GateStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import java.io.IOException;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 在认证绑定下接收 CI 数据，并在审计提交后可靠回写。 */
@Service
@Profile("middleware")
@EnableConfigurationProperties(GateWebhookProperties.class)
@RequiredArgsConstructor
public class GateWebhookService {

    /** CI 来源与用途绑定。 */
    private final GateWebhookProperties config;

    /** 验证原始字节签名。 */
    private final GateWebhookVerifier verifier;

    /** 执行真实门禁。 */
    private final GateService gates;

    /** 可靠回写收据。 */
    private final GateStore store;

    /** 外部摘要输出。 */
    private final GateComments comments;

    /** JSON 解码。 */
    private final ObjectMapper json;

    /** 校验 CI 命令。 */
    private final Validator validator;

    /**
     * 处理已发送真实评测标识的 CI 请求。
     *
     * @param project 项目。
     * @param policy 策略。
     * @param provider CI 来源。
     * @param bindingId 部署授权标识。
     * @param request 原始 HTTP 请求。
     * @return 平台审计、摘要和回写状态。
     */
    public GateWebhookVO accept(
            String project, String policy, String provider, String bindingId, HttpServletRequest request) {
        var binding = config.getBindings().get(bindingId);
        byte[] raw = read(request);
        String event = verifier.verify(binding, provider, project, policy, request, raw, Instant.now());
        var task = decode(raw);
        comments.validate(binding, task);
        var audit = gates.evaluate(project, policy, "ci:" + provider + ":" + bindingId, event, task);
        String markdown = comments.markdown(project, audit);
        boolean publish = binding.getGitlabUrl() != null || binding.getJenkinsJobUrl() != null;
        if (publish) {
            String target = binding.getJenkinsJobUrl() == null ? audit.getId()
                    : binding.getJenkinsJobUrl().toASCIIString().replaceFirst("/+$", "") + "/" + task.getBuildNumber();
            store.deliver(audit, target, () -> comments.publish(binding, task, audit.getId(), markdown));
        }
        return new GateWebhookVO(audit, markdown, publish);
    }

    /**
     * 在签名检查前限制正文大小。
     *
     * @param request 原始请求。
     * @return 受限正文。
     */
    private byte[] read(HttpServletRequest request) {
        try {
            byte[] data = request.getInputStream().readNBytes(16 * 1024 + 1);
            if (data.length <= 16 * 1024) {
                return data;
            }
        } catch (IOException exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "无法读取 Webhook 正文");
        }
        throw new HubException(ErrorCode.INVALID_PAYLOAD, "Webhook 正文超过大小限制");
    }

    /**
     * 将验签后的单一 JSON 对象解析为固定命令。
     *
     * @param raw 认证后的完整正文。
     * @return 已校验命令。
     */
    private GateRunRequest decode(byte[] raw) {
        try {
            GateRunRequest data = json.readerFor(GateRunRequest.class)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(raw);
            if (data != null && validator.validate(data).isEmpty()) {
                return data;
            }
        } catch (JsonProcessingException exception) {
            // 只返回固定命令格式错误。
        } catch (IOException exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "无法读取 Webhook 命令");
        }
        throw new HubException(ErrorCode.INVALID_PAYLOAD, "Webhook 命令字段无效");
    }
}
