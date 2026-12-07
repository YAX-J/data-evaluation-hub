package com.hub.pipeline.operator.dedup;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.model.DataSample;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.operator.BuiltinOperator;
import com.hub.pipeline.operator.OperatorState;
import com.hub.pipeline.operator.OperatorValues;
import com.hub.pipeline.operator.StatefulOperator;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 按规范化内容 SHA-256 去重，保留同分区最早出现的样本。 */
@Component
public class ExactDedupOperator extends BuiltinOperator implements StatefulOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.dedup.exact";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return describe("内容精确去重", "按规范化样本内容保留首条代表样本", PluginCapability.BATCH, Map.of());
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(
            List<DataSample> samples,
            PipelineContext context,
            OperatorState state) {
        OperatorValues.requireSplit(samples, context);
        var factory = new DataSampleService();
        var output = new ArrayList<DataSample>();
        for (var input : samples) {
            var sample = factory.create(input);
            var key = OperatorValues.digest(context.getSplit() + ":" + sample.getContentHash());

            if (state.get(key) == null) {
                state.put(key, "1", List.of());
                output.add(sample);
            }
        }

        return List.copyOf(output);
    }
}
