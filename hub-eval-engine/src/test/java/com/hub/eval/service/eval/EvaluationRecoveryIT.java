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
import java.math.BigDecimal;
import com.hub.eval.mapper.report.ReportScopeStore;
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
                verifyScopes(jdbc, store, body, parent);
            } finally {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 全量任务恢复后再提交预检，验证正式榜和单样本复评均保留全量结果。
     *
     * @param jdbc 测试库。
     * @param store 评测存储。
     * @param body 原始请求。
     * @param parent 全量任务。
     */
    private void verifyScopes(NamedParameterJdbcTemplate jdbc, EvaluationStore store, EvalRunRequest body, String parent) {
        body.setSamplingRate(new BigDecimal("0.05"));
        body.setSutIds(List.of("first"));
        String preview = store.reserve("project", "author", "preview", body, "d".repeat(64)).getId();
        store.link("project", preview, "first", "preview-task");
        store.markSucceeded("project", preview);
        // 超过旧上限的历史记录由数据库折叠，避免把所有子任务传给控制面。
        jdbc.update("""
                WITH history AS (
                    INSERT INTO eval_tasks(task_id, project_id, suite_id, name, requested_by, idempotency_key,
                            request_hash, config_snapshot, status, created_at)
                    SELECT 'old-' || n, project_id, suite_id, name, requested_by, 'old-' || n,
                        request_hash, config_snapshot, status, created_at - interval '1 day'
                    FROM eval_tasks CROSS JOIN generate_series(1,20001) n WHERE task_id=:parent
                    RETURNING task_id
                )
                INSERT INTO evaluation_inference_runs(project_id,eval_task_id,target_id,inference_task_id)
                SELECT 'project', task_id, 'first', 'child-' || task_id FROM history
                """, Map.of("parent", parent));
        var scope = new ReportScopeStore(jdbc);
        String suite = body.getSuiteId();
        assertThat(scope.children("project", suite, 100, "")).containsExactlyInAnyOrderEntriesOf(
                Map.of("first-task", "first", "second-task", "second"));
        assertThat(scope.children("project", suite, 5, "FIRST")).isEqualTo(Map.of("preview-task", "first"));
        assertThat(scope.children("project", suite, 5, "second")).isEmpty();
        assertThat(scope.children("other", suite, 100, "")).isEmpty();
        jdbc.update("INSERT INTO inference_run_epochs VALUES ('project','first-task',1)", Map.of());
        jdbc.update("""
                INSERT INTO inference_sample_checkpoints(project_id,task_id,sample_id,revision,succeeded,billed_tokens,result_json)
                VALUES ('project','first-task','case',1,true,0,'{"scores":{"quality":0.8,"accuracy":1}}'),
                       ('project','first-task','failed',1,false,0,'{}')
                """, Map.of());
        var samples = List.of("case", "failed");
        var versions = List.of("version");
        var result = scope.retests("project", versions, samples).get("version");
        assertThat(result).containsOnlyKeys("case");
        assertThat(result.get("case")).singleElement().satisfies(item -> {
            assertThat(item.getTaskId()).isEqualTo(parent);
            assertThat(item.getSuiteId()).isEqualTo(suite);
            assertThat(item.getScore()).isEqualTo(0.8);
        });
        assertThat(scope.retests("other", versions, samples)).isEmpty();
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
