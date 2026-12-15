package com.hub.eval.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.report.AnswerReviewRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.report.AnswerEvidenceVO;
import com.hub.eval.converter.report.AnswerEvidenceConverter;
import com.hub.eval.mapper.report.AnswerReviewStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 绑定实际评测范围的单题证据和人工复核。 */
@Service
@Validated
@Profile("middleware")
@RequiredArgsConstructor
public class AnswerEvidenceService {

    /** 任务与套件快照。 */
    private final EvaluationStore evaluations;

    /** 评测侧断点与意见。 */
    private final AnswerReviewStore reviews;

    /** 通过控制面读取授权的冻结样本。 */
    private final ControlPlaneClient control;

    /** 内部调用凭证。 */
    private final AuthorizationProperties authorization;

    /** 断点解析。 */
    private final ObjectMapper json;

    /**
     * 查询项目内某一题的回答、预期、自动评分和历史意见。
     *
     * @param project 项目。
     * @param task 评测任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @param http 登录会话。
     * @return 问答证据。
     */
    public AnswerEvidenceVO evidence(String project, String task, String sut, String sample, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return load(project, task, sut, sample, http, null, null);
    }

    /**
     * 追加意见，不允许客户端指定评审身份或改写评分。
     *
     * @param project 项目。
     * @param task 评测任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @param http 登录会话。
     * @param key 本次请求的幂等键。
     * @param review 复核依据。
     * @return 包含新记录的问答证据。
     */
    public AnswerEvidenceVO review(String project, String task, String sut, String sample, HttpServletRequest http,
            @NotNull UUID key, @Valid @NotNull AnswerReviewRequest review) {
        ProjectAuthorizationFilter.require(http, project, Permission.ARENA_REVIEW);
        if (!(http.getAttribute("hub.subject") instanceof String subject) || subject.isBlank()) {
            throw new HubException(ErrorCode.FORBIDDEN, "无法确认评审员身份");
        }
        return load(project, task, sut, sample, http, key, review);
    }

    /**
     * 从当前任务确定唯一版本和断点，校验来源后按需写入，再加载同指纹的历史。
     *
     * @param project 项目。
     * @param task 评测任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @param http 登录会话。
     * @param key 写入请求的幂等键。
     * @param review 写入时的复核意见，查询时为空。
     * @return 最新证据。
     */
    private AnswerEvidenceVO load(String project, String task, String sut, String sample, HttpServletRequest http,
            UUID key, AnswerReviewRequest review) {
        var run = evaluations.run(project, task);
        if (!run.getRequest().getSutIds().contains(sut) || !run.getChildren().containsKey(sut)) {
            throw new HubException(ErrorCode.NOT_FOUND, "该评测任务没有对应的被测版本");
        }
        var suite = evaluations.suite(project, run.getRequest().getSuiteId());
        try {
            var row = json.readTree(reviews.observation(project, task, sut, sample));
            if (!suite.getDatasetVersionId().equals(row.path("dataset_version_id").asText())
                    || !sut.equals(row.path("target_id").asText()) || !sample.equals(row.path("sample_id").asText())) {
                throw new HubException(ErrorCode.CONFLICT, "评测结果与冻结样本范围不一致");
            }
            var source = control.reportSamples(authorization.getInternalToken(), http.getHeader("Cookie"), project,
                    new EvalSourceSamplesRequest(suite.getDatasetId(), suite.getDatasetVersionId(), List.of(sample)))
                    .stream().filter(item -> sample.equals(item.getId())).findFirst()
                    .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "未找到对应的冻结样本"));
            String prediction = row.path("prediction_json").asText("");
            var output = prediction.isBlank() ? json.missingNode() : json.readTree(prediction).path("output");
            var evidence = AnswerEvidenceConverter.convert(json, project, task, sut, source, row, output);
            if (review != null) {
                validate(evidence, review);
                reviews.append(project, task, sut, sample, row.path("revision").asInt(),
                        (String) http.getAttribute("hub.subject"), key, review);
            }
            evidence.setReviews(reviews.history(project, task, sut, sample, evidence.getAnswerFingerprint()));
            return evidence;
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "当前评测结果无法解析");
        }
    }

    /**
     * 拒答需要独立核对正文是否夹带事实。没有回答时禁止登记语义判断。
     *
     * @param evidence 当前证据。
     * @param review 待提交的复核意见。
     */
    private void validate(AnswerEvidenceVO evidence, AnswerReviewRequest review) {
        if (!evidence.getAnswerFingerprint().equals(review.getAnswerFingerprint())) {
            throw new HubException(ErrorCode.CONFLICT, "答案已变化，请重新加载证据后复核");
        }
        if (!evidence.getErrorCode().isEmpty() || evidence.getAnswer().isBlank()) {
            throw new HubException(ErrorCode.CONFLICT, "调用失败或没有回答，无法复核");
        }
        if ("refused".equals(evidence.getDoneReason()) != (review.getContainsFacts() != null)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "仅拒答时必须明确核对正文是否夹带事实");
        }
        if (Boolean.TRUE.equals(review.getContainsFacts()) && "CORRECT".equals(review.getVerdict())) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "夹带事实的拒答不可判为正确");
        }
    }
}
