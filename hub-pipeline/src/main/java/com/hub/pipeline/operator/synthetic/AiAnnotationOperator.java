package com.hub.pipeline.operator.synthetic;

import java.io.Serial;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** AI 预标注及置信度路由部署入口。 */
@Component
public final class AiAnnotationOperator extends SyntheticOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** 供 SPI 发现部署描述，调用时必须绑定实际模型。 */
    public AiAnnotationOperator() {
        this(null);
    }

    /**
     * 绑定当前服务的受信模型路由。
     *
     * @param models 模型执行服务。
     */
    @Autowired
    public AiAnnotationOperator(SpringAiSyntheticModels models) {
        super(SyntheticKind.ANNOTATION, models);
    }
}
