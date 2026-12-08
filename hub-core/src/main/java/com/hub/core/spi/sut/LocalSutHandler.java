package com.hub.core.spi.sut;

import com.hub.core.vo.sut.LocalSutResult;
import java.util.Map;

/** 业务应用将本地模型、RAG 或 Agent 装配成临时 HTTP 被测对象的契约。 */
@FunctionalInterface
public interface LocalSutHandler {

    /**
     * 从映射后的样本输入产生标准输出及可选观测。
     *
     * @param input 输入对象。
     * @return 本地推理结果。
     */
    LocalSutResult predict(Map<String, Object> input);
}
