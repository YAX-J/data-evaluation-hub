package com.hub.core.spi.fixture;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.EvalMode;
import com.hub.core.enums.PairwiseOutcome;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PairwiseEvaluator;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.pipeline.BatchOperator;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.eval.PairwiseResult;
import com.hub.core.vo.sut.PredictionResult;
import java.util.List;

/** 仅供测试使用的 SPI 提供者集合，不随生产制品发布，也不代表真实业务算法。 */
public final class SpiFixtures {

    /** 禁止实例化测试提供者容器。 */
    private SpiFixtures() {}

    /** 返回输入内容的被测对象测试桩，用于验证适配接口和插件发现。 */
    public static class EchoSut implements SutAdapter {

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String type() {
            return "fixture-echo";
        }

        /**
         * 返回固定或透传的测试结果，用于验证插件接口的调用与结果语义。
         *
         * @param sample 当前输入或待验证的样本。
         * @param config 绑定项目与服务版本的被测对象配置。
         * @return 当前测试提供者构造的不可变结果。
         */
        @Override
        public PredictionResult predict(DataSample sample, SutConfig config) {
            return PredictionResult.builder()
                    .sampleId(sample.getSampleId())
                    .sutVersion(config.getSutVersion())
                    .output(sample.getPayload())
                    .latencyMs(0L)
                    .trace(List.of())
                    .build();
        }

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @param config 绑定项目与服务版本的被测对象配置。
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String canonicalConfigHash(SutConfig config) {
            return "a".repeat(64);
        }
    }

    /** 返回空结果的逐条算子测试桩，用于验证过滤语义。 */
    public static class FilterRow implements RowOperator {

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String id() {
            return "fixture-filter";
        }

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String version() {
            return "1";
        }

        /**
         * 返回固定或透传的测试结果，用于验证插件接口的调用与结果语义。
         *
         * @param sample 当前输入或待验证的样本。
         * @param context 固定项目、任务或输入版本的调用上下文。
         * @return 当前测试提供者构造的不可变结果。
         */
        @Override
        public List<DataSample> apply(DataSample sample, PipelineContext context) {
            return List.of();
        }
    }

    /** 返回不可修改输入副本的批量算子测试桩，用于验证批处理接口。 */
    public static class IdentityBatch implements BatchOperator {

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String id() {
            return "fixture-batch";
        }

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String version() {
            return "1";
        }

        /**
         * 返回固定或透传的测试结果，用于验证插件接口的调用与结果语义。
         *
         * @param samples 当前授权版本与分区中的输入样本列表。
         * @param context 固定项目、任务或输入版本的调用上下文。
         * @return 当前测试提供者构造的不可变结果。
         */
        @Override
        public List<DataSample> apply(List<DataSample> samples, PipelineContext context) {
            return List.copyOf(samples);
        }
    }

    /** 返回固定分值的单点评测测试桩，用于验证模式和结果类型。 */
    public static class Pointwise implements PointwiseEvaluator {

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String id() {
            return "fixture-pointwise";
        }

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String version() {
            return "1";
        }

        /**
         * 声明评测插件属于单点还是成对模式。
         *
         * @return 与具体评测接口一致的模式。
         */
        @Override
        public EvalMode evalMode() {
            return EvalMode.POINTWISE;
        }

        /**
         * 返回固定或透传的测试结果，用于验证插件接口的调用与结果语义。
         *
         * @param sample 当前输入或待验证的样本。
         * @param prediction 与输入样本对应的预测结果。
         * @param context 固定项目、任务或输入版本的调用上下文。
         * @return 当前测试提供者构造的不可变结果。
         */
        @Override
        public MetricScore evaluate(
                DataSample sample,
                PredictionResult prediction,
                EvaluationContext context) {
            return score(1.0);
        }
    }

    /** 返回平局的成对评测测试桩，用于验证模式和显式胜负结果。 */
    public static class Pairwise implements PairwiseEvaluator {

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String id() {
            return "fixture-pairwise";
        }

        /**
         * 返回固定的测试插件元数据，用于验证发现与方法约束；不代表生产算法。
         *
         * @return 当前测试提供者使用的固定元数据。
         */
        @Override
        public String version() {
            return "1";
        }

        /**
         * 声明评测插件属于单点还是成对模式。
         *
         * @return 与具体评测接口一致的模式。
         */
        @Override
        public EvalMode evalMode() {
            return EvalMode.PAIRWISE;
        }

        /**
         * 返回固定或透传的测试结果，用于验证插件接口的调用与结果语义。
         *
         * @param sample 当前输入或待验证的样本。
         * @param left 左侧待比较的预测结果。
         * @param right 右侧待比较的预测结果。
         * @param context 固定项目、任务或输入版本的调用上下文。
         * @return 当前测试提供者构造的不可变结果。
         */
        @Override
        public PairwiseResult evaluate(
                DataSample sample,
                PredictionResult left,
                PredictionResult right,
                EvaluationContext context) {
            return new PairwiseResult(PairwiseOutcome.TIE, score(0.5), score(0.5), "fixture tie");
        }
    }

    /**
     * 创建合法的指标得分测试对象。
     *
     * @param value 测试指标的原始分和归一化分值。
     * @return 包含分值和解释的指标得分。
     */
    private static MetricScore score(double value) {
        return new MetricScore("fixture", value, value, true, "fixture score");
    }
}
