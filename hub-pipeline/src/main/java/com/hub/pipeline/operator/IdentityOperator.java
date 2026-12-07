package com.hub.pipeline.operator;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import java.io.Serial;
import java.io.Serializable;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 真实直通算子，保持输入不可变，用于无清洗规则的合法流水线及执行器验证。 */
@Component
public class IdentityOperator implements RowOperator, PluginDescriptorProvider, Serializable {

    /** 无状态算子固定序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 返回稳定部署标识。
     *
     * @return 算子标识。
     */
    @Override
    public String id() {
        return "hub.identity";
    }

    /**
     * 返回实现版本。
     *
     * @return 固定版本。
     */
    @Override
    public String version() {
        return "1.0.0";
    }

    /**
     * 声明不接受参数的真实算子 Schema。
     *
     * @return 不可变插件声明。
     */
    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(
                id(),
                version(),
                "直通算子",
                "逐条保留输入样本及分区，不执行清洗或脱敏",
                PluginKind.OPERATOR,
                PluginCapability.ROW,
                Map.of("type", "object", "properties", Map.of(), "additionalProperties", false));
    }

    /**
     * 保留不可变输入，不生成伪造指标或改变分区。
     *
     * @param sample 当前真实输入。
     * @param context 冻结执行参数。
     * @return 原始样本的单元素只读列表。
     */
    @Override
    public List<DataSample> apply(DataSample sample, PipelineContext context) {
        return List.of(sample);
    }
}
