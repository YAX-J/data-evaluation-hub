package com.hub.pipeline.operator.synthetic;

import java.util.Arrays;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 可部署的生成任务及对应的稳定插件标识。 */
@Getter
@RequiredArgsConstructor
public enum SyntheticKind {

    /** 基于同一语义的种子扩增。 */
    SEED("hub.synthetic.evol-instruct", "种子扩增与指令演化"),
    /** 带原文证据的 RAG 问答。 */
    RAG("hub.synthetic.rag-qa", "文档切片问答生成"),
    /** 用已审查难例模式生成边界输入。 */
    BADCASE("hub.synthetic.badcase", "难例与边界样本合成"),
    /** 对已知标签分类并按置信度路由。 */
    ANNOTATION("hub.synthetic.annotation", "AI 预标注与置信度路由");

    /** 稳定插件标识。 */
    private final String id;

    /** 页面名称。 */
    private final String title;

    /**
     * 判断已冻结的部署是否消耗模型配额。
     *
     * @param id 插件标识。
     * @return 是否为模型算子。
     */
    public static boolean includes(String id) {
        return Arrays.stream(values()).anyMatch(kind -> kind.id.equals(id));
    }
}
