package com.hub.core.enums;

/** 目标适配器的显式推理能力。 */
public enum SutCapability {
    /** 生成回答。 */
    GENERATE,

    /** 流式输出。 */
    STREAM,

    /** 概率观测。 */
    LOGPROB,

    /** 工具调用。 */
    TOOL_CALL,

    /** 结构化结果。 */
    STRUCTURED,

    /** 多模态输入。 */
    MULTIMODAL
}
