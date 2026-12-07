package com.hub.pipeline.operator.synthetic;

import java.io.Serial;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 基于已审查模式的难例合成部署入口。 */
@Component
public final class BadcaseSynthesisOperator extends SyntheticOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** 供 SPI 发现部署描述，调用时必须绑定实际模型。 */
    public BadcaseSynthesisOperator() {
        this(null);
    }

    /**
     * 绑定当前服务的受信模型路由。
     *
     * @param models 模型执行服务。
     */
    @Autowired
    public BadcaseSynthesisOperator(SpringAiSyntheticModels models) {
        super(SyntheticKind.BADCASE, models);
    }
}
