package com.hub.eval.evaluator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.enums.AnswerExtractor;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import com.hub.eval.evaluator.deterministic.GroundedCitationEvaluator;
import com.hub.eval.evaluator.deterministic.ObjectiveMetrics;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 套件按指标记录固定错误码。 */
class SuiteScoringTest {

    /** 单指标异常不回传原文，也不丢失其他指标的失败分类。 */
    @Test
    void keepsOnlySafeFailureCodes() {
        var metrics = new ObjectiveMetrics();
        var context = new EvaluationContext("project", "task", "suite", Map.of("pattern", "[", "maxTokens", 1));
        var plan = new SuiteScoring(null, null, new BenchmarkSamples()).new RunScoring("native",
                Map.of(metrics.regex(), context, metrics.tokenF1(), context, metrics.schemaValidity(), context));
        var sample = new DataSample("id", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("reference", "x"));
        var result = new PredictionResult("id", "v1", Map.of("text", "sensitive input"), null, null, null, null, List.of());
        var outcome = new InferenceSampleOutcome(sample, "hash", result, null, 0);
        plan.score(outcome, sample);
        assertThat(outcome.getMetricFailures().values()).containsExactlyInAnyOrder(
                "METRIC_INPUT_TOO_LONG", "METRIC_CONFIG_INVALID", "METRIC_SCHEMA_INVALID");
    }

    /** 自定义模板提取失败保留专属失败码，且不破坏引用类指标的完整结构化字段。 */
    @Test
    void classifiesExtractionFailuresAndPreservesCitationOutput() {
        var store = mock(EvaluationStore.class);
        var catalog = mock(RuntimePluginCatalog.class);
        var metrics = new ObjectiveMetrics();
        var citation = new GroundedCitationEvaluator();
        var exact = metrics.exactMatch();
        var template = TaskTemplateSnapshot.builder().templateId("custom").version("1.0.0")
                .prompt("问题 {{q}}").variables(Set.of("q")).privateFields(Set.of("gold", "reference"))
                .extractor(AnswerExtractor.JSON_PATH).expression("$.extracted").source("internal/custom")
                .license("internal").checksum("a".repeat(64)).requiredCapabilities(Set.of()).build();
        Map<String, Object> config = Map.of("benchmark", "native", "taskTemplate", Map.of("templateId", "custom"));
        var suite = EvalSuiteVO.builder().id("suite").name("suite").datasetId("dataset")
                .datasetVersionId("v1").evaluatorIds(List.of("exact", "cite")).config(config)
                .createdAt(OffsetDateTime.now()).build();
        when(store.suite("p", "suite")).thenReturn(suite);
        when(store.template(config)).thenReturn(template);
        when(store.sourceTasks("p", "eval")).thenReturn(Map.of());
        when(store.bindings("p", "suite")).thenReturn(List.of(
                new EvalMetricBinding("exact", exact.id(), "1.0.0", Map.of()),
                new EvalMetricBinding("cite", citation.id(), "1.0.0", Map.of())));
        when(catalog.evaluator(exact.id(), "1.0.0")).thenReturn(exact);
        when(catalog.evaluator(citation.id(), "1.0.0")).thenReturn(citation);

        var plan = new SuiteScoring(store, catalog, new BenchmarkSamples()).prepare("p", "suite", "eval");
        var source = Map.of("kind", "post", "id", "1", "version", "v1", "quotes", List.of("原句"));
        var sample = new DataSample("s1", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(),
                Map.of("q", "测试", "reference", "A", "gold", Map.of("answerable", true, "sources", List.of(source))));
        var output = new LinkedHashMap<String, Object>();
        output.put("extracted", null);
        output.put("answer", "原句 [1]");
        output.put("doneReason", "stop");
        output.put("evidenceSufficient", true);
        output.put("citations", List.of(Map.of("kind", "post", "postId", "1", "snippet", "原句")));
        var prediction = new PredictionResult("s1", "v1", output, null, null, null, null, List.of());
        var outcome = new InferenceSampleOutcome(sample, "hash", prediction, null, 0);

        plan.score(outcome, sample);
        assertThat(outcome.getMetricFailures()).containsEntry(exact.id(), "METRIC_EXTRACTION_FAILED");
        assertThat(outcome.getMetrics().get(citation.id()).isPassed()).isTrue();

        var missing = new PredictionResult("s1", "v1", Map.of("text", "no field"), null, null, null, null, List.of());
        var missingOutcome = new InferenceSampleOutcome(sample, "hash", missing, null, 0);
        plan.score(missingOutcome, sample);
        assertThat(missingOutcome.getMetricFailures()).containsEntry(exact.id(), "METRIC_EXTRACTION_FAILED");
    }
}
