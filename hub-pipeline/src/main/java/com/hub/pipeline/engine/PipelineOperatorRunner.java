package com.hub.pipeline.engine;

import com.hub.core.bo.pipeline.PipelineBatchResult;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.BatchOperator;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.vo.registry.PluginVO;
import com.hub.infra.security.PipelinePrivacyProof;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.operator.OperatorState;
import com.hub.pipeline.operator.StatefulOperator;
import com.hub.pipeline.operator.privacy.PrivacyRedactionOperator;
import com.hub.pipeline.operator.synthetic.MeteredRowOperator;
import com.hub.pipeline.operator.synthetic.ModelCallMeter;
import com.hub.pipeline.service.registry.RuntimePluginCatalog;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 执行真实已部署算子，并在边界核对固定版本、输入不可变性及模态和分区。 */
@Service
@RequiredArgsConstructor
public class PipelineOperatorRunner {

    /** 当前实际部署实例。 */
    private final RuntimePluginCatalog runtime;

    /** 不可变样本规范化与指纹校验。 */
    private final DataSampleService samples;

    /**
     * 核对参与汇合的每个终点都由实际内置脱敏实现收尾。
     *
     * @param snapshot 冻结图及插件绑定。
     * @param sinks 实际参与汇合的最终节点。
     * @return 所有最终节点均有脱敏覆盖时为真。
     */
    public boolean providesPrivacyCoverage(PipelineSnapshot snapshot, List<PipelineNode> sinks) {
        return !sinks.isEmpty() && sinks.stream().allMatch(node -> {
            var binding = snapshot.getPlugins().get(node.getId());
            return PipelinePrivacyProof.OPERATOR_ID.equals(binding.getPluginId())
                    && runtime.resolve(binding.getPluginId(), binding.getVersion()) instanceof PrivacyRedactionOperator;
        });
    }

    /**
     * 对一个有界批次执行冻结节点，返回真实输出；扩展输出也必须受数量上界保护。
     *
     * @param projectId 项目。
     * @param runId 实际运行或预览标识。
     * @param inputVersionId 固定输入版本。
     * @param node 冻结节点定义。
     * @param binding 冻结插件部署契约。
     * @param input 同分区有界输入。
     * @return 已规范化且保留源血缘的真实结果。
     */
    public PipelineBatchResult apply(
            String projectId,
            String runId,
            String inputVersionId,
            PipelineNode node,
            PluginVO binding,
            List<DataSample> input) {
        return apply(projectId, runId, inputVersionId, node, binding, input, new OperatorState());
    }

    /**
     * 使用当前节点状态处理批次，状态写入由执行器随检查点提交。
     *
     * @param projectId 项目。
     * @param runId 当前运行。
     * @param inputVersionId 固定输入版本。
     * @param node 冻结节点。
     * @param binding 固定插件声明。
     * @param input 有界输入。
     * @param state 当前节点状态。
     * @return 有界真实输出和过滤计数。
     */
    public PipelineBatchResult apply(
            String projectId,
            String runId,
            String inputVersionId,
            PipelineNode node,
            PluginVO binding,
            List<DataSample> input,
            OperatorState state) {
        return apply(projectId, runId, inputVersionId, node, binding, input, state, null);
    }

    /**
     * 执行正式批次，只有模型算子使用当前租约的用量接口。
     *
     * @param projectId 项目。
     * @param runId 运行。
     * @param inputVersionId 固定输入。
     * @param node 冻结节点。
     * @param binding 固定插件。
     * @param input 有界输入。
     * @param state 节点专有状态。
     * @param meter 模型用量通道，无模型的预览可为空。
     * @return 真实批次指标与样本。
     */
    public PipelineBatchResult apply(
            String projectId,
            String runId,
            String inputVersionId,
            PipelineNode node,
            PluginVO binding,
            List<DataSample> input,
            OperatorState state,
            ModelCallMeter meter) {
        if (input.isEmpty()) {
            return new PipelineBatchResult(List.of(), 0);
        }
        if (input.size() > 1000 || binding == null) {
            throw invalid();
        }

        var implementation = runtime.resolve(binding.getPluginId(), binding.getVersion());

        if (!(implementation instanceof PluginDescriptorProvider provider)) {
            throw invalid();
        }

        var descriptor = provider.descriptor();

        if (!descriptor.getPluginId().equals(binding.getPluginId())
                || !descriptor.getVersion().equals(binding.getVersion())
                || descriptor.getKind() != binding.getKind()
                || descriptor.getCapability() != binding.getCapability()
                || !descriptor.getName().equals(binding.getName())
                || !descriptor.getDescription().equals(binding.getDescription())
                || !descriptor.getConfigSchema().equals(binding.getConfigSchema())) {
            throw new HubException(ErrorCode.CONFLICT, "当前算子部署与冻结契约不一致");
        }

        var first = input.getFirst();
        for (var sample : input) {
            if (sample.getSplit() != first.getSplit()
                    || sample.getModality() != first.getModality()) {
                throw invalid();
            }
            samples.verify(sample);
        }
        var context =
                new PipelineContext(
                        projectId,
                        runId,
                        inputVersionId,
                        first.getSplit(),
                        node.getConfig(),
                        node.getId());
        var output = new ArrayList<DataSample>();
        long filtered = 0;

        if (implementation instanceof RowOperator row) {
            for (var sample : input) {
                var values =
                        row instanceof MeteredRowOperator metered && meter != null
                                ? metered.apply(sample, context, meter)
                                : row.apply(sample, context);

                if (values == null
                        || values.size() > 1000
                        || output.size() + values.size() > 1000) {
                    throw invalid();
                }
                if (values.isEmpty()) {
                    filtered++;
                }
                output.addAll(values);
            }
        } else if (implementation instanceof BatchOperator batch) {
            var values =
                    batch instanceof StatefulOperator operator
                            ? operator.apply(List.copyOf(input), context, state)
                            : batch.apply(List.copyOf(input), context);

            if (values == null || values.size() > 1000) {
                throw invalid();
            }
            output.addAll(values);
            filtered = Math.max(0, input.size() - values.size());
        } else {
            throw invalid();
        }

        var normalized = new ArrayList<DataSample>();
        for (var sample : output) {
            if (sample == null
                    || sample.getSplit() != first.getSplit()
                    || sample.getModality() != first.getModality()) {
                throw invalid();
            }

            var lineage = new LinkedHashSet<>(sample.getSourceLineage());
            lineage.add(inputVersionId);
            normalized.add(
                    samples.create(
                            new DataSample(
                                    sample.getSampleId(),
                                    sample.getModality(),
                                    sample.getSplit(),
                                    List.copyOf(lineage),
                                    sample.getTags(),
                                    sample.getPayload(),
                                    sample.getContentHash())));
        }

        return new PipelineBatchResult(List.copyOf(normalized), filtered);
    }

    /**
     * 拒绝不完整输出或跨分区变换，不将原始插件错误写入公开运行。
     *
     * @return 统一契约错误。
     */
    private HubException invalid() {
        return new HubException(ErrorCode.INVALID_PAYLOAD, "算子输出必须为有界、同模态且同分区的有效不可变样本");
    }
}
