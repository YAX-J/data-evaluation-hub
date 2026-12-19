package com.hub.eval.converter.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.report.AnswerEvidenceVO;
import com.hub.eval.sut.SutFingerprint;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** 仅投影核对所需字段，禁止透传原始样本、推理跟踪或计量信息。 */
public final class AnswerEvidenceConverter {

    /** 禁止实例化。 */
    private AnswerEvidenceConverter() {}

    /**
     * 按冻结样本还原预期，按原始位置保留片段，包括缺失或异常的条目。
     *
     * @param json 服务序列化配置。
     * @param project 项目。
     * @param task 父任务。
     * @param sut 被测版本。
     * @param source 冻结样本。
     * @param row 断点行。
     * @param output 被测对象输出。
     * @return 单题证据，不含历史。
     */
    public static AnswerEvidenceVO convert(ObjectMapper json, String project, String task, String sut,
            DatasetSampleVO source, JsonNode row, JsonNode output) {
        JsonNode payload = json.valueToTree(source.getPayload());
        var gold = payload.path("gold");
        var sources = new ArrayList<AnswerEvidenceVO.Source>();
        if (gold.path("sources").isArray()) {
            for (var item : gold.path("sources")) {
                sources.add(new AnswerEvidenceVO.Source(item.path("kind").asText(""), identifier(item.path("id")),
                        item.path("version").asText(""), texts(item.path("quotes"))));
            }
        }
        var citations = new ArrayList<AnswerEvidenceVO.Citation>();
        if (output.path("citations").isArray()) {
            for (var item : output.path("citations")) {
                citations.add(new AnswerEvidenceVO.Citation(item.path("kind").asText(""),
                        identifier(item.path("postId")), item.path("title").asText(""),
                        item.path("version").asText(""), item.path("chunkIndex").asText(""),
                        item.path("snippet").asText("")));
            }
        }
        var scores = new LinkedHashMap<String, Double>();
        var reasons = new LinkedHashMap<String, String>();
        row.path("scores").fields().forEachRemaining(entry -> {
            if (entry.getValue().isNumber()) {
                scores.put(entry.getKey(), entry.getValue().doubleValue());
            }
        });
        row.path("reasons").fields().forEachRemaining(entry -> reasons.put(entry.getKey(), entry.getValue().asText("")));
        String error = row.path("error_code").asText("");
        String fingerprint = fingerprint(project, task, sut, source.getId(), row, output);
        return AnswerEvidenceVO.builder().sampleId(source.getId())
                .prompt(payload.path("prompt").asText(payload.path("question").asText("")))
                .answerable(gold.path("answerable").isBoolean() ? gold.get("answerable").booleanValue() : null)
                .expectedAnswer(gold.path("expectedAnswer").asText("")).refusals(texts(gold.path("refusals")))
                .absentTitles(texts(gold.path("absentTitles")))
                .sources(sources).answer(answer(output))
                .doneReason(output.path("doneReason").asText(""))
                .evidenceSufficient(output.path("evidenceSufficient").isBoolean()
                        ? output.get("evidenceSufficient").booleanValue() : null)
                .citations(citations).scores(scores).reasons(reasons)
                .errorCode(error.matches("[A-Z0-9_]{0,80}") ? error : "INFERENCE_ERROR")
                .answerFingerprint(fingerprint).build();
    }

    /**
     * 优先保留问答服务的正文，缺失时读取沙箱等适配器的标准文本。禁止把轨迹或整个输出当成回答。
     *
     * @param output 预测输出对象。
     * @return 原始回答文本，无有效正文时返回空串。
     */
    public static String answer(JsonNode output) {
        for (String field : List.of("answer", "text")) {
            var value = output.path(field);
            if (value.isTextual() && !value.textValue().isBlank()) {
                return value.textValue();
            }
        }
        return "";
    }

    /**
     * 统计和单题复核共用的指纹。保留候选片段顺序，避免回答更新后沿用历史意见。
     *
     * @param project 项目。
     * @param task 评测父任务。
     * @param sut 被测版本。
     * @param sample 样本标识。
     * @param row 推理断点。
     * @param output 被测回答。
     * @return 绑定本次回答和样本范围的指纹。
     */
    public static String fingerprint(String project, String task, String sut, String sample,
            JsonNode row, JsonNode output) {
        return SutFingerprint.hash(List.of(project, task, sut, sample,
                row.path("dataset_version_id").asText(), row.path("sample_hash").asText(),
                answer(output), output.path("doneReason"), output.path("evidenceSufficient"),
                output.path("citations")));
    }

    /**
     * 统一数字型文章编号的十进制展示。
     *
     * @param id 来源编号。
     * @return 可直接比对的文本。
     */
    private static String identifier(JsonNode id) {
        return id.isNumber() ? id.decimalValue().stripTrailingZeros().toPlainString() : id.asText("");
    }

    /**
     * 忽略非字符串的参考内容。
     *
     * @param array 参考文本数组。
     * @return 原序文本。
     */
    private static List<String> texts(JsonNode array) {
        var values = new ArrayList<String>();
        if (array.isArray()) {
            for (var value : array) {
                if (value.isTextual()) {
                    values.add(value.textValue());
                }
            }
        }
        return values;
    }
}
