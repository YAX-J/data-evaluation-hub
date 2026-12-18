package com.hub.eval.evaluator.deterministic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 同一实例可以核验不同项目的冻结引用格式。 */
class GroundedCitationEvaluatorTest {

    /** 项目键和证据字段不会在调用之间串用。 */
    @Test
    void supportsIndependentCitationFormats() {
        var evaluator = new GroundedCitationEvaluator();
        for (String kind : List.of("article", "file")) {
            String field = kind + "Id";
            String text = kind + "Excerpt";
            var reference = Map.of("kind", kind, "id", "doc-1", "version", "v", "quotes", List.of("证据"));
            var sample = new DataSample("s", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(),
                    Map.of("gold", Map.of("answerable", true, "sources", List.of(reference))));
            var prediction = new PredictionResult("s", "v", Map.of("answer", "证据 #1", "status", "stop",
                    "evidenceSufficient", true, "citations", List.of(Map.of("kind", kind, field, "doc-1", text, "证据"))),
                    null, null, null, null, List.of());
            var context = new EvaluationContext(kind, "t", "suite", Map.of("sourceType", kind, "sourceIdField", field,
                    "snippetField", text, "citationPattern", " #([0-9]+)", "refusalStatusField", "status"));
            assertThat(evaluator.evaluate(sample, prediction, context).isPassed()).isTrue();
        }
    }

    /** 自定义引用格式应准确拦下段内夹带编号、不误杀普通方括号数字，并拒绝非法正则。 */
    @Test
    void detectsEmbeddedCustomCitationsAndAllowsPlainBrackets() {
        var evaluator = new GroundedCitationEvaluator();
        var reference = Map.of("kind", "doc", "id", "d1", "version", "v1", "quotes", List.of("[2026] 年度结论"));
        var sample = new DataSample("s", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(),
                Map.of("gold", Map.of("answerable", true, "sources", List.of(reference))));
        var baseOptions = Map.<String, Object>of("sourceType", "doc", "sourceIdField", "docId",
                "snippetField", "excerpt", "citationPattern", " #([1-9][0-9]*)", "refusalStatusField", "status");
        var context = new EvaluationContext("p", "t", "suite", baseOptions);

        var okPrediction = new PredictionResult("s", "v1", Map.of("answer", "[2026] 年度结论 #1", "status", "stop",
                "evidenceSufficient", true, "citations",
                List.of(Map.of("kind", "doc", "docId", "d1", "excerpt", "[2026] 年度结论"))),
                null, null, null, null, List.of());
        assertThat(evaluator.evaluate(sample, okPrediction, context).isPassed()).isTrue();

        var embeddedPrediction = new PredictionResult("s", "v1", Map.of("answer", "[2026] #1 年度结论 #1",
                "status", "stop", "evidenceSufficient", true, "citations",
                List.of(Map.of("kind", "doc", "docId", "d1", "excerpt", "[2026] #1 年度结论"))),
                null, null, null, null, List.of());
        assertThat(evaluator.evaluate(sample, embeddedPrediction, context).isPassed()).isFalse();

        var badContext = new EvaluationContext("p", "t", "suite", Map.of("sourceType", "doc",
                "sourceIdField", "docId", "snippetField", "excerpt", "citationPattern", "[unclosed",
                "refusalStatusField", "status"));
        assertThatThrownBy(() -> evaluator.evaluate(sample, okPrediction, badContext))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("METRIC_CONFIG_INVALID");
    }
}
