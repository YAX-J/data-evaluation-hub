package com.hub.pipeline.operator.synthetic;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import lombok.Getter;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;

/** 由受信部署代码组装的模型及项目授权，禁止外部请求提供端点或明文凭证。 */
@Getter
public final class SyntheticModelBinding {

    /** 冻结节点使用的部署模型标识。 */
    private final String modelRef;

    /** 允许当前模型使用的部署凭证别名。 */
    private final String credentialRef;

    /** 显式授权项目，空集拒绝全部项目。 */
    private final Set<String> projects;

    /** 实际调用模型，须禁用隐式重试与工具调用，提供真实 Token 用量。 */
    private final ChatModel model;

    /** 单请求最多输出的 Token 数，由实际模型客户端配置执行。 */
    private final int outputTokens;

    /** 模型协议和系统模板的 Token 上界裕量。 */
    private final int framingTokens;

    /** 模型支持结构化输出时，为本次调用生成独立的参数。 */
    private final Function<Map<String, Object>, ChatOptions> schemaOptions;

    /**
     * 注册受控部署，不读取工作区用户参数或任何动态端点。
     *
     * @param modelRef 模型固定标识。
     * @param credentialRef 凭证别名。
     * @param projects 授权项目。
     * @param model 实际带超时的连接。
     * @param outputTokens 部署最大输出 Token。
     * @param framingTokens 模型协议和系统模板最大额外用量。
     */
    public SyntheticModelBinding(
            String modelRef,
            String credentialRef,
            Set<String> projects,
            ChatModel model,
            int outputTokens,
            int framingTokens) {
        this(modelRef, credentialRef, projects, model, outputTokens, framingTokens, schema -> null);
    }

    /**
     * 注册支持约束模型输出结构的部署。
     *
     * @param modelRef 模型固定标识。
     * @param credentialRef 部署凭证别名。
     * @param projects 授权项目。
     * @param model 正式模型实例。
     * @param outputTokens 单次模型输出上界。
     * @param framingTokens 模型模板额外用量上界。
     * @param schemaOptions 从内部 Schema 构建供应商选项。
     */
    public SyntheticModelBinding(
            String modelRef,
            String credentialRef,
            Set<String> projects,
            ChatModel model,
            int outputTokens,
            int framingTokens,
            Function<Map<String, Object>, ChatOptions> schemaOptions) {
        if (modelRef == null
                || !modelRef.matches("[A-Za-z0-9._:/-]{1,128}")
                || credentialRef == null
                || !credentialRef.matches("[A-Za-z0-9._:/-]{1,128}")
                || model == null
                || outputTokens < 1
                || outputTokens > 8192
                || framingTokens < 1
                || framingTokens > 4096
                || schemaOptions == null) {
            throw new IllegalArgumentException("模型绑定参数不合法");
        }
        this.modelRef = modelRef;
        this.credentialRef = credentialRef;
        this.projects = Set.copyOf(projects);
        this.model = model;
        this.outputTokens = outputTokens;
        this.framingTokens = framingTokens;
        this.schemaOptions = schemaOptions;
    }
}
