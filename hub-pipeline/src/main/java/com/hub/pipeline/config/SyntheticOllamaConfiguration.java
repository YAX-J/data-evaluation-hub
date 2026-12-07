package com.hub.pipeline.config;

import com.hub.pipeline.operator.synthetic.SyntheticModelBinding;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 可选本机模型配置，只有部署启用的单一项目可用。 */
@Configuration
@ConditionalOnProperty(prefix = "hub.synthetic.ollama", name = "enabled", havingValue = "true")
public class SyntheticOllamaConfiguration {

    /**
     * 使用 Spring AI 注册本机已有模型，限制连接、生成长度和目标地址。
     *
     * @param project 唯一授权项目。
     * @param model 部署固定的本机模型名称。
     * @return 绑定本机连接的模型部署。
     */
    @Bean
    SyntheticModelBinding localSyntheticModel(
            @Value("${hub.synthetic.ollama.project}") String project,
            @Value("${hub.synthetic.ollama.model}") String model) {
        var client =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        var requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(40));
        var api =
                OllamaApi.builder()
                        .baseUrl("http://127.0.0.1:11434")
                        .restClientBuilder(RestClient.builder().requestFactory(requests))
                        .build();
        int outputTokens = 384;
        var options =
                OllamaOptions.builder()
                        .model(model)
                        .temperature(0.0)
                        .seed(42)
                        .numPredict(outputTokens)
                        .numCtx(12288)
                        .truncate(false)
                        .internalToolExecutionEnabled(false)
                        .format("json")
                        .build();
        var chatModel = OllamaChatModel.builder().ollamaApi(api).defaultOptions(options).build();

        return new SyntheticModelBinding(
                model,
                "local",
                Set.of(project),
                chatModel,
                outputTokens,
                512,
                schema -> {
                    var structured = options.copy();
                    // 本机模型对单个问答使用 JSON 模式，应用侧仍检查完整结构。
                    if (schema.get("properties") instanceof Map<?, ?> fields && fields.containsKey("items")) {
                        structured.setFormat(schema);
                    } else {
                        structured.setFormat("json");
                    }

                    return structured;
                });
    }
}
