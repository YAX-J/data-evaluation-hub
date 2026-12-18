package com.hub.eval.scheduler;

import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.sut.SutFingerprint;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.eval.analytics.ClickHouseClient;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.report.ReportPricing;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 先持久化样本结果和计费，再以固定分区与修订投递分析库。 */
@Component
@Profile("middleware")
@ConditionalOnProperty(prefix = "hub.analytics", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class InferenceResultStore {

    /** ClickHouse UTC DateTime64 文本格式。 */
    private static final DateTimeFormatter OBSERVED = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS");

    /** 持久化样本断点与投递确认。 */
    private final InferenceCheckpointMapper checkpoints;

    /** 评测明细分析库。 */
    private final ClickHouseClient clickHouse;

    /** JSONEachRow 编码器。 */
    private final ObjectMapper json;

    /** 记录当前执行的可核算成本和缓存观测。 */
    private final ReportPricing pricing;

    /**
     * 保存本次样本的稳定分析行，禁止无效代次写入。
     *
     * @param lease 控制面任务及领取代次。
     * @param config 固定调用版本。
     * @param configHash 实际运行配置指纹。
     * @param outcome 当前样本的安全结果。
     */
    public void record(TaskLeaseVO lease, SutConfig config, String configHash, InferenceSampleOutcome outcome) {
        var view = lease.getTask();
        var prediction = outcome.getPrediction();
        var sample = outcome.getSample();
        var row = new LinkedHashMap<String, Object>();
        row.put("project_id", lease.getProjectId());
        row.put("eval_task_id", view.getId());
        row.put("target_id", lease.getPayload().get("targetId"));
        row.put("sut_version", config.getSutVersion());
        row.put("config_hash", configHash);
        row.put("sample_id", sample.getSampleId());
        row.put("sample_hash", outcome.getSampleHash());
        row.put("dataset_version_id", lease.getPayload().get("datasetVersionId"));
        row.put("split", sample.getSplit().name());
        row.put("latency_ms", prediction == null ? null : prediction.getLatencyMs());
        row.put("ttft_ms", prediction == null ? null : prediction.getTtftMs());
        row.put("input_tokens", prediction == null ? null : prediction.getInputTokens());
        row.put("output_tokens", prediction == null ? null : prediction.getOutputTokens());
        row.put("error_code", outcome.getErrorCode());
        var scores = new LinkedHashMap<String, Double>();
        var raw = new LinkedHashMap<String, Double>();
        var reasons = new LinkedHashMap<>(outcome.getMetricFailures());
        var passed = new LinkedHashMap<String, Integer>();
        outcome.getMetrics().forEach((metric, value) -> {
            scores.put(metric, value.getScore());
            if (value.getRawScore() != null) {
                raw.put(metric, value.getRawScore());
            }
            reasons.put(metric, value.getReason());
            passed.put(metric, value.isPassed() ? 1 : 0);
        });
        row.put("scores", scores);
        row.put("raw_scores", raw);
        row.put("reasons", reasons);
        row.put("passed", passed);
        row.put("event_month", view.getCreatedAt().withOffsetSameInstant(ZoneOffset.UTC)
                .toLocalDate().withDayOfMonth(1).toString());
        row.put("observed_at", OBSERVED.format(OffsetDateTime.now(ZoneOffset.UTC)));
        row.put("revision", lease.getAttempt());

        try {
            String predictionJson = "";
            if (prediction != null) {
                ObjectNode wire = json.valueToTree(prediction);
                wire.set("sampleTags", json.valueToTree(sample.getTags()));
                String prior = lease.getAttempt() > 1
                        ? checkpoints.priorPrediction(lease.getProjectId(), view.getId(), sample.getSampleId()) : null;
                pricing.write(wire, prior == null ? json.missingNode() : json.readTree(prior.isBlank() ? "null" : prior),
                        (String) lease.getPayload().get("targetId"), outcome);
                predictionJson = json.writeValueAsString(wire);
            }
            row.put("prediction_json", predictionJson);
            Object question = sample.getPayload().getOrDefault("prompt", sample.getPayload().get("question"));
            String prompt = prediction != null && question instanceof String text && text.length() <= 8192 ? text : null;
            boolean complete = prediction != null && outcome.getMetricFailures().isEmpty();
            if (!checkpoints.save(lease.getProjectId(), view.getId(), sample.getSampleId(), lease.getAttempt(),
                    complete, outcome.getBilledTokens(), json.writeValueAsString(row), prompt)) {
                throw new IllegalStateException("当前推理代次已失效或重复写入");
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("推理结果无法序列化");
        }
    }

    /**
     * 投递有界待写明细，重放使用相同分区、排序键和修订。
     *
     * @param lease 当前任务。
     */
    public void flush(TaskLeaseVO lease) {
        String project = lease.getProjectId();
        String task = lease.getTask().getId();
        var pending = checkpoints.pending(project, task);
        while (!pending.isEmpty()) {
            String body = pending.stream().map(row -> Objects.toString(row.get("body"))).collect(Collectors.joining("\n"));
            clickHouse.execute("INSERT INTO eval_sample_results FORMAT JSONEachRow\n" + body);
            for (var row : pending) {
                checkpoints.published(project, task, (String) row.get("sample_id"), (int) row.get("revision"));
            }
            pending = checkpoints.pending(project, task);
        }
    }

    /**
     * 恢复源任务输出，清空工程观测和推理用量，不写入实时推理缓存。
     *
     * @param project 项目。
     * @param source 源子任务。
     * @param input 本次投影。
     * @param version 目标版本。
     * @return 未计新裁判费用的预测。
     */
    InferenceSampleOutcome replay(String project, String source, DataSample input, String version) {
        String hash = SutFingerprint.sample(input);
        try {
            var value = json.readValue(checkpoints.replay(project, source, input.getSampleId(), hash),
                    PredictionResult.class);
            if (!version.equals(value.getSutVersion()) || !input.getSampleId().equals(value.getSampleId())) {
                throw new IllegalArgumentException();
            }
            var prediction = new PredictionResult(input.getSampleId(), version, value.getOutput(), null, null,
                    0L, 0L, value.getTrace(), null, true);
            return new InferenceSampleOutcome(input, hash, prediction, null, 0L, true);
        } catch (JsonProcessingException | RuntimeException invalid) {
            return new InferenceSampleOutcome(input, hash, null, "PREDICTION_SNAPSHOT_UNAVAILABLE", 0L, true);
        }
    }
}
