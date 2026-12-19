package com.hub.eval.evaluator.benchmark;

import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.enums.AnswerExtractor;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 标准数据适配保持样本身份并隐藏评判字段。 */
class BenchmarkSamplesTest {

    /** 固定模板注册组件。 */
    private final BenchmarkSamples benchmarks = new BenchmarkSamples();

    /** 四种 Benchmark 使用真实规范字段，标准化答案时不将参考内容发送给模型。 */
    @Test
    void loadsAllNamedBenchmarkFormats() {
        var mmlu = benchmarks.adapt(sample(DataSplit.EVAL,
                Map.of("question", "Q", "choices", List.of("A", "B", "C", "D"), "answer", 2)), "mmlu");
        assertThat(mmlu.getPayload()).containsEntry("reference", "C");
        assertThat(benchmarks.input(mmlu, "mmlu").getPayload()).containsOnlyKeys("prompt");
        var ceval = benchmarks.adapt(sample(DataSplit.GOLD,
                Map.of("question", "问题", "A", "甲", "B", "乙", "C", "丙", "D", "丁", "answer", "B")), "C-Eval");
        assertThat(ceval.getPayload()).containsEntry("reference", "B");
        assertThat(benchmarks.answer("Answer: B。", "ceval")).isEqualTo("B");
        var gsm = benchmarks.adapt(sample(DataSplit.EVAL, Map.of("question", "Q", "answer", "计算过程\n#### 1,520.0")), "gsm8k");
        assertThat(gsm.getPayload()).containsEntry("reference", "1520");
        var code = benchmarks.adapt(sample(DataSplit.EVAL,
                Map.of("prompt", "def f():", "entry_point", "f", "test", "def check(f): assert f() == 1")), "HumanEval");
        assertThat(benchmarks.input(code, "humaneval").getPayload()).containsOnlyKeys("prompt");
    }

    /** 工具名及参数约束只供离线评判，不能随原生请求泄露给被测 Agent。 */
    @Test
    void keepsExpectedToolsForScoringOnly() {
        for (String field : List.of("expected_tools", "expectedTools")) {
            var tools = List.of(Map.of("name", "get_weather", "schema", Map.of("required", List.of("location"))));
            var source = sample(DataSplit.EVAL, Map.of("prompt", "Weather in Beijing?", field, tools));
            var evaluated = benchmarks.adapt(source, "native");
            assertThat(benchmarks.input(evaluated, "native").getPayload()).containsOnlyKeys("prompt");
            assertThat(evaluated.getPayload()).containsEntry(field, tools);
        }
    }

    /** 防御性拒绝训练分区进入任何 Benchmark 执行。 */
    @Test
    void refusesTrainSplit() {
        assertThatThrownBy(() -> benchmarks.adapt(sample(DataSplit.TRAIN, Map.of("prompt", "Q")), "native"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 创建不可变版本样本。
     *
     * @param split 分区。
     * @param payload 字段对象。
     * @return 测试样本。
     */
    private DataSample sample(DataSplit split, Map<String, Object> payload) {
        return new DataSample("sample", Modality.TEXT, split, List.of("version"), List.of(), payload);
    }

    /** 非递归替换，私有字段保留给评判器，不进入适配器。 */
    @Test
    void rendersOnlyPermittedVariablesAndExtractsAnswer() {
        var template = TaskTemplateSnapshot.builder().templateId("example").version("1")
                .prompt("问题 {{q}}").variables(Set.of("q")).privateFields(Set.of("hidden"))
                .extractor(AnswerExtractor.REGEX).expression("结果 ([0-9]+)").source("fixture")
                .license("test").checksum("a".repeat(64)).requiredCapabilities(Set.of()).build();
        var source = sample(DataSplit.EVAL, Map.of("q", "{{hidden}}", "hidden", "secret", "gold", "answer"));
        var rendered = benchmarks.render(source, template);
        assertThat(rendered.getPayload()).containsKey("hidden");
        assertThat(benchmarks.project(rendered, template).getPayload()).isEqualTo(Map.of("prompt", "问题 {{hidden}}"));
        assertThat(benchmarks.extract(Map.of("text", "结果 42"), template)).isEqualTo("42");
        assertThatThrownBy(() -> benchmarks.extract(Map.of("text", "x".repeat(32769)), template))
                .hasMessage("METRIC_INPUT_TOO_LONG");
    }
}
