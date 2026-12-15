package com.hub.eval.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.dto.report.AnswerReviewRequest;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.exception.HubException;
import com.hub.eval.mapper.report.AnswerReviewStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import java.net.URI;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 在临时 PostgreSQL 模式中验证单题读取和追加式复核。 */
class AnswerReviewStorageIT {

    /**
     * 迁移后验证幂等、历史隔离、并发重跑保护和原始分数保持不变。
     *
     * @throws Exception 数据库准备或清理失败。
     */
    @Test
    void preservesScoresAndIsolatesReviewHistory() throws Exception {
        String url = System.getenv("HUB_IT_PG_URL");
        String user = System.getenv("HUB_IT_PG_USERNAME");
        String password = System.getenv("HUB_IT_PG_PASSWORD");
        String schema = "it_review_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
            try {
                var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?")
                        + "currentSchema=" + schema, user, password);
                Flyway.configure().dataSource(source).defaultSchema(schema).schemas(schema).load().migrate();
                var jdbc = new NamedParameterJdbcTemplate(source);
                String task = prepare(jdbc);
                var store = new AnswerReviewStore(jdbc);
                var before = store.observation("p", task, "sut", "sample");
                assertThatThrownBy(() -> store.observation("other", task, "sut", "sample"))
                        .isInstanceOf(HubException.class);
                assertThatThrownBy(() -> store.observation("p", "child", "sut", "sample"))
                        .isInstanceOf(HubException.class);
                var review = new AnswerReviewRequest();
                String fingerprint = "1".repeat(64);
                review.setAnswerFingerprint(fingerprint);
                review.setVerdict("UNSURE");
                review.setComment("证据不足");
                UUID key = UUID.randomUUID();
                store.append("p", task, "sut", "sample", 1, "a", key, review);
                store.append("p", task, "sut", "sample", 1, "a", key, review);
                review.setVerdict("INCORRECT");
                review.setContainsFacts(true);
                assertThatThrownBy(() -> store.append("p", task, "sut", "sample", 1, "a", key, review))
                        .isInstanceOf(HubException.class);
                assertThatThrownBy(() -> store.append("p", task, "sut", "sample", 2, "b", key, review))
                        .isInstanceOf(HubException.class);
                store.append("p", task, "sut", "sample", 1, "b", key, review);
                var history = store.history("p", task, "sut", "sample", fingerprint);
                assertThat(history).hasSize(2);
                assertThat(history.getFirst().getReviewerId()).isEqualTo("b");
                assertThat(history.getFirst().getContainsFacts()).isTrue();
                assertThat(history.getLast().getContainsFacts()).isNull();
                assertThat(store.history("p", task, "sut", "sample", "2".repeat(64))).isEmpty();
                assertThat(store.history("p", task, "other", "sample", fingerprint)).isEmpty();
                assertThat(store.count("p", task, "sut")).isOne();
                assertThat(store.count("other", task, "sut")).isZero();
                assertThat(store.observations("p", task, "sut", 0, 50)).containsExactly(before);
                assertThat(store.observations("p", task, "sut", 1, 50)).isEmpty();
                var current = Map.of("sample", fingerprint);
                assertThat(store.latest("p", task, "sut", current)).containsOnlyKeys("sample")
                        .containsEntry("sample", "INCORRECT");
                assertThat(store.latest("p", task, "sut", Map.of("sample", "2".repeat(64)))).isEmpty();
                assertThat(store.latest("p", "child", "sut", current)).isEmpty();
                assertThat(store.latest("other", task, "sut", current)).isEmpty();
                assertThat(store.observation("p", task, "sut", "sample")).isEqualTo(before);
            } finally {
                sql.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 创建隔离的父任务、推理子任务及样本断点。
     *
     * @param jdbc 临时评测模式。
     * @return 父任务标识。
     */
    private String prepare(NamedParameterJdbcTemplate jdbc) {
        var json = new ObjectMapper();
        var registration = new SutRegistrationRequest();
        registration.setName("Fixture");
        registration.setVersion("v1");
        registration.setAdapterId("http-rest");
        registration.setEndpoint(URI.create("https://fixture.invalid"));
        registration.setConfig(Map.of());
        new SutRegistryMapper(jdbc, json).insert("p", "sut", registration);
        var store = new EvaluationStore(jdbc, json);
        var request = new EvalSuiteRequest();
        request.setName("Fixture");
        request.setDatasetId("dataset");
        request.setDatasetVersionId("v1");
        String metric = "hub.metric.stellar-citation";
        request.setEvaluatorIds(List.of(metric));
        var suite = store.createSuite("p", request, "EVAL", List.of(new EvalMetricBinding(metric, metric, "1.0.0", Map.of())));
        var run = new EvalRunRequest();
        run.setSuiteId(suite.getId());
        run.setName("Fixture");
        run.setSutIds(List.of("sut"));
        var task = store.reserve("p", "author", "key", run, "9".repeat(64)).getId();
        store.link("p", task, "sut", "child");
        var checkpoints = new InferenceCheckpointMapper(jdbc);
        checkpoints.begin("p", "child", 1);
        checkpoints.save("p", "child", "sample", 1, true, 0, store.encode(Map.of("scores", Map.of(metric, 0))));
        return task;
    }
}
