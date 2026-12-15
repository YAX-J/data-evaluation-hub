package com.hub.eval.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.report.AnswerQualityItemVO;
import com.hub.eval.converter.report.AnswerEvidenceConverter;
import com.hub.eval.mapper.report.AnswerReviewStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 以已完成的推理子任务为边界，批量读取质量统计所需的最小字段。 */
@Service
@Validated
@Profile("middleware")
@RequiredArgsConstructor
public class AnswerQualityService {

    /** 任务与冻结套件。 */
    private final EvaluationStore evaluations;

    /** 评测断点与最新复核。 */
    private final AnswerReviewStore reviews;

    /** 控制面授权样本接口。 */
    private final ControlPlaneClient control;

    /** 内部请求凭证。 */
    private final AuthorizationProperties authorization;

    /** 与单题证据共用解析配置。 */
    private final ObjectMapper json;

    /**
     * 按版本读取完整评测的一页观测。每页只批量查询一次标注和一次复核。
     *
     * @param project 项目。
     * @param task 评测父任务。
     * @param sut 被测版本。
     * @param page 从一开始的页码。
     * @param size 每页最多五十题，与控制面样本接口一致。
     * @param http 登录会话。
     * @return 逐题语义统计输入。
     * @throws HubException 任务未完成、版本不在任务中或来源不匹配。
     */
    public PageVO<AnswerQualityItemVO> quality(String project, String task, String sut,
            @Min(1) int page, @Min(1) @Max(50) int size, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var run = evaluations.run(project, task);
        String child = run.getChildren().get(sut);
        if (child == null || !run.getRequest().getSutIds().contains(sut)) {
            throw new HubException(ErrorCode.NOT_FOUND, "该评测任务没有对应的被测版本");
        }
        String token = authorization.getInternalToken();
        String cookie = http.getHeader("Cookie");
        if (!control.completedReportTasks(token, cookie, project, new ReportTaskScopeRequest(List.of(child)))
                .contains(child)) {
            throw new HubException(ErrorCode.CONFLICT, "请等待该版本推理成功完成");
        }
        var suite = evaluations.suite(project, run.getRequest().getSuiteId());
        long total = reviews.count(project, task, sut);
        long offset = (page - 1L) * size;
        if (offset >= total) {
            return new PageVO<>(List.of(), total, page, size);
        }
        var answers = new LinkedHashMap<String, String>();
        var items = new ArrayList<AnswerQualityItemVO>();
        try {
            for (String raw : reviews.observations(project, task, sut, offset, size)) {
                var row = json.readTree(raw);
                String id = row.path("sample_id").asText("");
                if (id.isBlank() || answers.containsKey(id) || row.path("sample_hash").asText("").isBlank()
                        || !suite.getDatasetVersionId().equals(row.path("dataset_version_id").asText())
                        || !sut.equals(row.path("target_id").asText())
                        || !child.equals(row.path("eval_task_id").asText())) {
                    throw mismatch();
                }
                String prediction = row.path("prediction_json").asText("");
                var output = prediction.isBlank() ? json.missingNode() : json.readTree(prediction).path("output");
                answers.put(id, AnswerEvidenceConverter.fingerprint(project, task, sut, id, row, output));
                items.add(new AnswerQualityItemVO(id, row.get("sample_hash").asText(), null, null,
                        outcome(row, output), passed(row), null));
            }
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "无法解析评测断点");
        }
        if (items.size() != Math.min(total - offset, size)) {
            throw mismatch();
        }
        var request = new EvalSourceSamplesRequest(suite.getDatasetId(), suite.getDatasetVersionId(),
                List.copyOf(answers.keySet()));
        var labels = new LinkedHashMap<String, JsonNode>();
        for (var sample : control.reportSamples(token, cookie, project, request)) {
            if (!answers.containsKey(sample.getId()) || labels.put(sample.getId(),
                    json.valueToTree(sample.getPayload())) != null) {
                throw mismatch();
            }
        }
        if (!labels.keySet().equals(answers.keySet())) {
            throw mismatch();
        }
        var verdicts = reviews.latest(project, task, sut, answers);
        for (var item : items) {
            var payload = labels.get(item.getSampleId());
            var category = payload.path("category");
            if (category.isTextual() && category.textValue().matches("[\\p{L}\\p{N}_.-]{1,64}")) {
                item.setCategory(category.textValue());
            }
            var answerable = payload.path("gold").path("answerable");
            if (answerable.isBoolean()) {
                item.setAnswerable(answerable.booleanValue());
            }
            if (!"ERROR".equals(item.getOutcome())) {
                item.setVerdict(verdicts.get(item.getSampleId()));
            }
        }
        return new PageVO<>(items, total, page, size);
    }

    /**
     * 区分显式拒答、有效回答、异常和无法判定的输出。缺失状态不能推断为正常回答。
     *
     * @param row 推理断点。
     * @param output 回答输出。
     * @return 互斥的作答状态。
     */
    private String outcome(JsonNode row, JsonNode output) {
        if (!row.path("error_code").asText("").isEmpty()) {
            return "ERROR";
        }
        if (!output.path("answer").isTextual() || output.path("answer").asText().isBlank()) {
            return "UNKNOWN";
        }
        return switch (output.path("doneReason").asText()) {
            case "stop" -> "ANSWERED";
            case "refused" -> "REFUSED";
            default -> "UNKNOWN";
        };
    }

    /**
     * 只采用评判器实际给出的通过标记，未评分时不补默认值。
     *
     * @param row 推理断点。
     * @return 各指标的通过标记。
     */
    private Map<String, Boolean> passed(JsonNode row) {
        var flags = new LinkedHashMap<String, Boolean>();
        row.path("passed").fields().forEachRemaining(entry -> {
            var value = entry.getValue();
            if (value.isBoolean()) {
                flags.put(entry.getKey(), value.booleanValue());
            } else if (value.isIntegralNumber() && (value.asText().equals("0") || value.asText().equals("1"))) {
                flags.put(entry.getKey(), value.intValue() == 1);
            }
        });
        return flags;
    }

    /**
     * 对缺失、混入或重复数据拒绝给出部分统计。
     *
     * @return 不含样本正文的范围错误。
     */
    private HubException mismatch() {
        return new HubException(ErrorCode.CONFLICT, "评测结果与冻结样本范围不一致");
    }
}
