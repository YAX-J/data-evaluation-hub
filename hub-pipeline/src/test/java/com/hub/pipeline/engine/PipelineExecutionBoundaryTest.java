package com.hub.pipeline.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelinePosition;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.BatchOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.operator.IdentityOperator;
import com.hub.pipeline.service.pipeline.PipelineDagValidator;
import com.hub.pipeline.service.pipeline.PipelineJson;
import com.hub.pipeline.service.registry.RuntimePluginCatalog;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

/** 真实逐条与批量插件的执行边界及有界预览回归，不使用伪造成功结果。 */
class PipelineExecutionBoundaryTest {

    /** 独立部署目录夹具。 */
    private GenericApplicationContext context;

    /** 真实执行边界。 */
    private PipelineOperatorRunner runner;

    /** 真实样本规范化。 */
    private final DataSampleService samples = new DataSampleService();

    /** 建立三个不同能力的真实插件实例，目录仍走生产发现逻辑。 */
    @BeforeEach
    void setup() {
        context = new GenericApplicationContext();
        context.registerBean("identityFixture", IdentityOperator.class);
        context.registerBean(KeepFirstBatch.class);
        context.registerBean(ChangePartition.class);
        context.refresh();
        runner = new PipelineOperatorRunner(new RuntimePluginCatalog(context), samples);
    }

    /** 测试结束释放本地 Spring 容器。 */
    @AfterEach
    void close() {
        context.close();
    }

    /** 有界批量算子保留真实返回数量，并报告实际过滤数。 */
    @Test
    void reportsActualBatchFiltering() {
        var operator = context.getBean(KeepFirstBatch.class);
        var node = node();
        var result =
                runner.apply(
                        "project",
                        "run",
                        "version",
                        node,
                        binding(operator.descriptor()),
                        List.of(sample("one"), sample("two"), sample("three")));
        assertEquals(1, result.getSamples().size());
        assertEquals(2, result.getFilteredCount());
        assertEquals(List.of("version"), result.getSamples().getFirst().getSourceLineage());
    }

    /** 即使内容哈希相同，算子也不能将训练样本改成评测或金标分区。 */
    @Test
    void rejectsPartitionMutationAndFrozenDeploymentDrift() {
        var operator = context.getBean(ChangePartition.class);
        assertThrows(
                HubException.class,
                () ->
                        runner.apply(
                                "project",
                                "run",
                                "version",
                                node(),
                                binding(operator.descriptor()),
                                List.of(sample("one"))));
        var frozen = binding(context.getBean("identityFixture", IdentityOperator.class).descriptor());
        frozen.setDescription("已漂移的声明");
        assertThrows(
                HubException.class,
                () ->
                        runner.apply(
                                "project",
                                "run",
                                "version",
                                node(),
                                frozen,
                                List.of(sample("one"))));
    }

    /** 预览只读取前一百条，计数来自真实算子调用且不需要对象存储或数据库。 */
    @Test
    void previewIsBoundedAndReportsRealMetrics() {
        var graph = new PipelineWriteRequest("预览", "", List.of(node()), List.of(), 1L);
        var frozen =
                new PipelineSnapshot(
                        graph,
                        Map.of(
                                "node",
                                binding(context.getBean("identityFixture", IdentityOperator.class).descriptor())));
        var preview =
                new LocalPipelineExecutor(
                        new PipelineDagValidator(new PipelineJson(new ObjectMapper())),
                        runner,
                        samples);
        var input =
                IntStream.range(0, 150)
                        .mapToObj(
                                index ->
                                        new DatasetSampleVO(
                                                "row-" + index,
                                                Modality.TEXT,
                                                DataSplit.TRAIN,
                                                Map.<String, Object>of("prompt", "文本 " + index),
                                                List.<String>of()))
                        .toList();
        var result = preview.preview("project", "version", frozen, input);
        assertEquals(100, result.getSamples().size());
        assertEquals(100, result.getNodes().getFirst().getInputCount());
        assertEquals(100, result.getNodes().getFirst().getOutputCount());
        assertEquals(0, result.getNodes().getFirst().getFilteredCount());
    }

    /**
     * 创建真实哈希和分区的不可变样本。
     *
     * @param id 样本标识。
     * @return 规范样本。
     */
    private DataSample sample(String id) {
        return samples.create(
                new DataSample(
                        id,
                        Modality.TEXT,
                        DataSplit.TRAIN,
                        List.of("version"),
                        List.of(),
                        Map.of("prompt", id),
                        null));
    }

    /**
     * 创建有效节点夹具。
     *
     * @return 固定节点。
     */
    private PipelineNode node() {
        return new PipelineNode("node", "registered", "节点", new PipelinePosition(0, 0), Map.of());
    }

    /**
     * 从真实部署声明构建受保护协议返回的固定登记视图。
     *
     * @param descriptor 真实声明。
     * @return 固定登记夹具。
     */
    private PluginVO binding(PluginDescriptor descriptor) {
        return PluginVO.builder()
                .id("registered")
                .pluginId(descriptor.getPluginId())
                .version(descriptor.getVersion())
                .name(descriptor.getName())
                .description(descriptor.getDescription())
                .kind(descriptor.getKind())
                .capability(descriptor.getCapability())
                .configSchema(descriptor.getConfigSchema())
                .build();
    }

    /** 真实批量测试算子，每批仅保留首条，验证执行器确实调用 BatchOperator。 */
    static class KeepFirstBatch implements BatchOperator, PluginDescriptorProvider {

        /** {@inheritDoc} */
        @Override
        public String id() {
            return "test.keep-first";
        }

        /** {@inheritDoc} */
        @Override
        public String version() {
            return "1";
        }

        /** {@inheritDoc} */
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(
                    id(),
                    version(),
                    "批量夹具",
                    "真实过滤夹具",
                    PluginKind.OPERATOR,
                    PluginCapability.BATCH,
                    Map.of("type", "object"));
        }

        /** {@inheritDoc} */
        @Override
        public List<DataSample> apply(List<DataSample> input, PipelineContext context) {
            return input.isEmpty() ? List.of() : List.of(input.getFirst());
        }
    }

    /** 故意违反分区契约的部署夹具，用于证明服务端失败关闭。 */
    static class ChangePartition extends IdentityOperator {

        /** {@inheritDoc} */
        @Override
        public String id() {
            return "test.change-partition";
        }

        /** {@inheritDoc} */
        @Override
        public List<DataSample> apply(DataSample input, PipelineContext context) {
            return List.of(
                    new DataSample(
                            input.getSampleId(),
                            input.getModality(),
                            DataSplit.EVAL,
                            input.getSourceLineage(),
                            input.getTags(),
                            input.getPayload(),
                            input.getContentHash()));
        }
    }
}
