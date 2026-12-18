package com.hub.eval.evaluator.judge;

import com.hub.eval.sut.SutFingerprint;
import java.util.List;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.eval.sut.OpenAiCompatibleSutAdapter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.ToString;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** 裁判只能选择部署者配置的 Spring AI 模型，量表与项目参数不包含密钥。 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(JudgeModelRegistry.Properties.class)
public class JudgeModelRegistry {

    /** 可选的已注册 Spring AI 模型。 */
    private final ListableBeanFactory beans;

    /** 裁判专用部署配置。 */
    private final Properties configuration;

    /** 复用 D7 已验证的出站网络、敏感头保护和限流。 */
    private final OpenAiCompatibleSutAdapter adapter;

    /**
     * 解析受信模型别名。
     *
     * @param project 当前项目。
     * @param alias 裁判别名。
     * @return Spring AI 模型。
     */
    ChatModel model(String project, String alias) {
        if (!alias.matches("[a-zA-Z0-9_-]{1,64}")) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "裁判别名无效");
        }
        var entry = configuration.getModels().get(alias);
        if (entry != null) {
            String reference = entry.getApiKey() == null || entry.getApiKey().isBlank() ? null : "judge-" + alias;
            var config = new SutConfig(project, alias, entry.getEndpoint(), reference, Map.of("model", entry.getModel()));
            return adapter.chatModel(config, () -> entry.getApiKey().getBytes(StandardCharsets.UTF_8));
        }
        ChatModel registered = beans.getBeansOfType(ChatModel.class).get(alias);
        if (registered == null) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "裁判模型尚未部署");
        }
        return registered;
    }

    /**
     * 构建受限裁判参数。
     *
     * @param alias 已选择别名。
     * @return Spring AI 配置。
     */
    ChatOptions options(String alias) {
        var entry = configuration.getModels().get(alias);
        var options = ChatOptions.builder().temperature(0.0).maxTokens(512);
        if (entry != null) {
            options.model(entry.getModel());
        }
        return options.build();
    }

    /**
     * 绑定受信端点、模型和推理参数。外部 Bean 没有稳定模型版本时跳过缓存。
     *
     * @param alias 已校验别名。
     * @return 模型指纹或空值。
     */
    String fingerprint(String alias) {
        var entry = configuration.getModels().get(alias);
        if (entry == null || entry.getEndpoint() == null || entry.getModel() == null) {
            return null;
        }
        var options = options(alias);
        return SutFingerprint.hash(List.of(entry.getEndpoint(), entry.getModel(),
                options.getTemperature(), options.getMaxTokens(),
                SutFingerprint.hash(entry.getApiKey() == null ? "" : entry.getApiKey())));
    }

    /** 裁判模型部署设置。 */
    @Data
    @ConfigurationProperties("hub.evaluation.judge")
    public static class Properties {

        /** 别名及对应端点。 */
        private Map<String, Model> models = Map.of();
    }

    /** 单个受信裁判的访问参数。 */
    @Data
    public static class Model {

        /** 完整聊天服务端点。 */
        private URI endpoint;

        /** 部署固定的模型名。 */
        private String model;

        /** 裁判服务密钥，仅由部署环境配置。 */
        @ToString.Exclude
        private String apiKey;
    }
}
