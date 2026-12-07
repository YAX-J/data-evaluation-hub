package com.hub.pipeline.operator.filter;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.pipeline.StratifiedQuotaConfig;
import com.hub.core.enums.PluginCapability;
import com.hub.core.model.DataSample;
import com.hub.pipeline.operator.BuiltinOperator;
import com.hub.pipeline.operator.OperatorState;
import com.hub.pipeline.operator.OperatorValues;
import com.hub.pipeline.operator.StatefulOperator;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 按标签或意图分层，在固定输入顺序中保存每层最先出现的配额内样本。 */
@Component
public class StratifiedQuotaOperator extends BuiltinOperator implements StatefulOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.filter.stratified-quota";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return describe(
                "按标签分层限额",
                "按标签或意图分层保留固定数量的样本",
                PluginCapability.BATCH,
                Map.of("labelField", field(), "limitPerLabel", integer(1, 1000000)),
                "limitPerLabel");
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(
            List<DataSample> samples,
            PipelineContext context,
            OperatorState state) {
        OperatorValues.requireSplit(samples, context);
        var config = OperatorValues.config(context, StratifiedQuotaConfig.class);
        var field = config.getLabelField();
        int limit = config.getLimitPerLabel();
        var output = new ArrayList<DataSample>();
        for (var sample : samples) {
            var label = sample.getPayload().get(field);
            String category =
                    label instanceof String text && !text.isBlank() ? "label:" + text : "missing";
            String key = OperatorValues.digest(context.getSplit() + ":" + category);
            var previous = state.get(key);
            int consumed = previous == null ? 0 : Integer.parseInt(previous);

            if (consumed < limit) {
                state.put(key, Integer.toString(consumed + 1), List.of());
                output.add(sample);
            }
        }

        return List.copyOf(output);
    }
}
