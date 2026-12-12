package com.hub.eval.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.eval.EvalChildObservation;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.service.sut.SutRegistryService;
import com.hub.infra.security.AuthorizationProperties;
import java.net.URI;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 在真实 PostgreSQL 上验证重启补偿、取消状态持久化和报告分页。 */
class EvaluationRecoveryIT {

    /** 两项已接收的子任务可自动补回，部分取消的父任务禁止再次分发。 */
    @Test
    void reconcilesExpiredDispatchAndIndexesReports() throws Exception {
        String url = Objects.requireNonNull(System.getenv("HUB_IT_PG_URL"));
        String user = Objects.requireNonNull(System.getenv("HUB_IT_PG_USERNAME"));
        String password = Objects.requireNonNull(System.getenv("HUB_IT_PG_PASSWORD"));
        String schema = "it_eval_recovery_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password);
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            try {
                var dataSource = new DriverManagerDataSource(
                        url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
                Flyway.configure().dataSource(dataSource).defaultSchema(schema).schemas(schema).load().migrate();
                var jdbc = new NamedParameterJdbcTemplate(dataSource);
                var json = new ObjectMapper();
                var store = new EvaluationStore(jdbc, json);
                var registry = new SutRegistryMapper(jdbc, json);
                for (String id : List.of("first", "second")) {
                    var sut = new SutRegistrationRequest();
                    sut.setName(id);
                    sut.setVersion("1");
                    sut.setAdapterId("http-rest");
                    sut.setEndpoint(URI.create("https://sut.example.test"));
                    sut.setConfig(Map.of());
                    registry.insert("project", id, sut);
                }
                var suite = new EvalSuiteRequest();
                suite.setName("恢复套件");
                suite.setDatasetId("dataset");
                suite.setDatasetVersionId("version");
                suite.setEvaluatorIds(List.of("metric"));
                var saved = store.createSuite("project", suite, "EVAL",
                        List.of(new EvalMetricBinding("metric", "metric", "1", Map.of())));
                var body = new EvalRunRequest();
                body.setSuiteId(saved.getId());
                body.setName("验收报告");
                body.setSutIds(List.of("first", "second"));
                String parent = store.reserve("project", "author", "complete", body, "a".repeat(64)).getId();
                String missing = store.reserve("project", "author", "missing", body, "b".repeat(64)).getId();
                String cancelled = store.reserve("project", "author", "cancelled", body, "c".repeat(64)).getId();
                var token = UUID.randomUUID();
                assertThat(store.beginDispatch("project", parent, token)).isTrue();
                assertThat(store.beginDispatch("project", parent, UUID.randomUUID())).isFalse();
                assertThat(store.claimReconciliation(32)).isEmpty();
                jdbc.update("""
                        UPDATE eval_tasks SET reconcile_at = now() - interval '1 second',
                            dispatch_until = CASE WHEN dispatch_token IS NULL THEN NULL ELSE now() - interval '1 second' END
                        """, Map.of());
                assertThat(store.renewDispatch("project", parent, token)).isFalse();
                store.link("project", cancelled, "first", "cancelled-task");
                assertThat(store.beginDispatch("project", cancelled, token)).isTrue();
                store.finishCancelledDispatch("project", cancelled, token);
                assertThat(store.run("project", cancelled).getSubmissionError())
                        .isEqualTo(EvaluationStore.CANCELLED_SUBMISSION);
                assertThat(store.beginDispatch("project", cancelled, UUID.randomUUID())).isFalse();

                var control = mock(ControlPlaneClient.class);
                when(control.evaluationChildren(any(), eq("project"), any())).thenReturn(List.of(
                        observation(parent, "first", "first-task", "author"),
                        observation(parent, "second", "second-task", "author"),
                        observation(missing, "first", "foreign-task", "other-user"),
                        observation(cancelled, "first", "cancelled-task", "author")));
                new EvaluationReconciler(new EvaluationStore(jdbc, new ObjectMapper()), control,
                        new AuthorizationProperties()).reconcile();

                var recovered = store.run("project", parent);
                assertThat(recovered.getChildren()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("first", "first-task", "second", "second-task"));
                assertThat(recovered.getSubmissionError()).isNull();
                assertThat(store.run("project", missing).getSubmissionError()).isEqualTo("EVALUATION_SUBMISSION_INCOMPLETE");
                assertThat(store.run("project", missing).getChildren()).isEmpty();
                var cancelledPage = store.runsPage("project", "", TaskStatus.CANCELLED,
                        saved.getId(), "first", 1, 1);
                assertThat(cancelledPage.getItems()).singleElement()
                        .satisfies(run -> assertThat(run.getId()).isEqualTo(cancelled));
                var page = store.succeeded("project", "验收", 1, 1);
                assertThat(page.getTotal()).isEqualTo(1);
                assertThat(page.getItems().getFirst().getId()).isEqualTo(parent);
                assertThat(store.succeeded("project", "验收", 2, 1).getItems()).isEmpty();
                assertThat(store.succeeded("other", "", 1, 1).getTotal()).isZero();
            } finally {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 模拟控制面保留的真实提交回执。
     *
     * @param parent 父运行。
     * @param target 被测版本。
     * @param id 子任务标识。
     * @param subject 原始提交者。
     * @return 已完成的子任务观测。
     */
    private EvalChildObservation observation(String parent, String target, String id, String subject) {
        return new EvalChildObservation(id, parent, target, subject,
                SutRegistryService.inferenceKey(EvaluationService.childKey(parent, target)), TaskStatus.SUCCEEDED);
    }
}
