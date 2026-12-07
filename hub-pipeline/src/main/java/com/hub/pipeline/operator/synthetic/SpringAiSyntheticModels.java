package com.hub.pipeline.operator.synthetic;

import com.hub.core.dto.pipeline.SyntheticOperatorConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

/** 项目隔离的 Spring AI 门面，业务算子与具体模型供应商解耦。 */
@Service
@RequiredArgsConstructor
public class SpringAiSyntheticModels {

    /** 由部署显式启用的连接。 */
    private final List<SyntheticModelBinding> bindings;

    /**
     * 校验模型和凭证别名都与已授权项目精确绑定。
     *
     * @param projectId 当前项目。
     * @param config 冻结模型参数。
     * @return 唯一匹配部署。
     */
    public SyntheticModelBinding require(String projectId, SyntheticOperatorConfig config) {
        return require(projectId, config.getModelRef(), config.getCredentialRef());
    }

    /**
     * 在流水线定义持久化前校验原始模型配置中的部署引用。
     *
     * @param projectId 当前项目。
     * @param modelRef 节点提供的模型别名。
     * @param credentialRef 节点提供的凭证别名。
     * @return 唯一匹配部署。
     */
    public SyntheticModelBinding require(String projectId, Object modelRef, Object credentialRef) {
        var matches =
                bindings.stream()
                        .filter(
                                value ->
                                        value.getModelRef().equals(modelRef)
                                                && value.getCredentialRef().equals(credentialRef)
                                                && value.getProjects().contains(projectId))
                        .toList();

        if (matches.size() != 1) {
            throw new HubException(ErrorCode.CONFLICT, "项目未启用该模型与凭证绑定");
        }

        return matches.getFirst();
    }

    /**
     * 用固定系统说明和经过挑选的输入调用一次模型，先记录用量再处理内容。
     *
     * @param binding 已授权部署。
     * @param system 固定系统说明。
     * @param source 待处理输入的 JSON 文本。
     * @param schema 此次期望的媒体无关结构。
     * @param meter 当前任务计量。
     * @return 原始模型输出，调用方须进行严格结构校验。
     */
    public String call(
            SyntheticModelBinding binding,
            String system,
            String source,
            Map<String, Object> schema,
            ModelCallMeter meter) {
        long ceiling =
                system.getBytes(StandardCharsets.UTF_8).length
                        + (long) source.getBytes(StandardCharsets.UTF_8).length
                        + binding.getFramingTokens()
                        + binding.getOutputTokens();
        List<Message> messages = List.of(new SystemMessage(system), new UserMessage(source));
        var options = binding.getSchemaOptions().apply(schema);
        var prompt = options == null ? new Prompt(messages) : new Prompt(messages, options);
        meter.begin(ceiling);
        ChatResponse response;

        try {
            response = binding.getModel().call(prompt);
        } catch (RuntimeException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "PIPELINE_MODEL_OUTCOME_UNKNOWN");
        }
        if (response == null
                || response.getMetadata() == null
                || response.getMetadata().getUsage() == null
                || response.getMetadata().getUsage().getPromptTokens() == null
                || response.getMetadata().getUsage().getCompletionTokens() == null) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_MODEL_USAGE_MISSING");
        }

        var usage = response.getMetadata().getUsage();
        long input = usage.getPromptTokens();
        long completion = usage.getCompletionTokens();
        long actual = input + completion;

        if (input <= 0 || completion < 0 || actual > ceiling) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_MODEL_USAGE_INVALID");
        }
        meter.complete(actual);

        if (response.getResult() == null
                || response.getResult().getOutput() == null
                || response.getResult().getOutput().getText() == null) {
            return "";
        }

        return response.getResult().getOutput().getText();
    }
}
