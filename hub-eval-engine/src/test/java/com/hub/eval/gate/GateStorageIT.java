package com.hub.eval.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.gate.GateEvidence;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.dto.gate.GateConfigurationRequest;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.GateStatus;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.mapper.gate.GateStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.infra.security.AuthorizationProperties;
import java.math.BigDecimal;
import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;

/** 在隔离 PostgreSQL 验证完整门禁执行、不可变审计和回写幂等收据。 */
class GateStorageIT {

    /**
     * 验证真实策略及审计查询、基线范围、幂等和回写收据。
     *
     * @throws Exception 隔离数据库或迁移失败。
     */
    @Test
    void persistsAndReplaysOnlyProjectAudit() throws Exception {
        String url = Objects.requireNonNull(System.getenv("HUB_IT_PG_URL"));
        String user = Objects.requireNonNull(System.getenv("HUB_IT_PG_USERNAME"));
        String password = Objects.requireNonNull(System.getenv("HUB_IT_PG_PASSWORD"));
        String schema = "it_gate_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password);
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            try {
                var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?")
                        + "currentSchema=" + schema, user, password);
                Flyway.configure().dataSource(source).defaultSchema(schema).schemas(schema)
                        .locations("classpath:db/migration").load().migrate();
                var jdbc = new NamedParameterJdbcTemplate(source);
                var json = new ObjectMapper().findAndRegisterModules();
                var evaluations = new EvaluationStore(jdbc, json);
                var sut = new SutRegistrationRequest();
                sut.setName("Fixture SUT");
                sut.setVersion("1");
                sut.setAdapterId("http-rest");
                sut.setEndpoint(URI.create("https://fixture.invalid"));
                sut.setConfig(Map.of());
                new SutRegistryMapper(jdbc, json).insert("project", "sut", sut);
                var sourceSuite = suite(evaluations, "suite");
                var otherSuite = suite(evaluations, "other");
                String candidate = evaluation(evaluations, sourceSuite, "candidate");
                String baseline = evaluation(evaluations, sourceSuite, "baseline");
                String foreignSuite = evaluation(evaluations, otherSuite, "invalid");
                var store = new GateStore(jdbc, json);
                var reports = mock(GateAnalytics.class);
                var control = mock(ControlPlaneClient.class);
                var completion = TaskRunVO.builder().status(TaskStatus.SUCCEEDED).checkpoint(Map.of(
                        "total", 2, "commitSha", "a".repeat(40), "performanceMode", false)).build();
                when(control.gateEvidence("test-token", "project", "candidate-child")).thenReturn(completion);
                when(control.gateEvidence("test-token", "project", "baseline-child")).thenReturn(completion);
                when(reports.find(eq("project"), eq("candidate-child"), eq("sut"), eq(2L), anyList()))
                        .thenReturn(Map.of(0, new GateEvidence(new BigDecimal("0.93"), 1, List.of("flagged"))));
                when(reports.find(eq("project"), eq("baseline-child"), eq("sut"), eq(2L), anyList()))
                        .thenReturn(Map.of(0, new GateEvidence(new BigDecimal("0.96"), 0, List.of())));
                var authorization = new AuthorizationProperties();
                authorization.setInternalToken("test-token");
                var beans = new StaticListableBeanFactory(Map.of("reports", reports));
                var service = new GateService(store, evaluations, control, authorization,
                        beans.getBeanProvider(GateAnalytics.class), new GateDecision());

                var write = http("project", Permission.GATE_WRITE);
                var read = http("project", Permission.PROJECT_READ);
                var policy = new GateConfigurationRequest();
                policy.setName("发布策略");
                policy.setSuiteId(sourceSuite);
                policy.setBaselineTaskId(baseline);
                policy.setRules(List.of(new GateRuleConfig("quality", ComparisonOperator.GTE, 0.8, 0.04, 0.05, true, null)));
                var saved = service.save("project", null, policy, write);
                assertEquals(1, service.policies("project", "", 1, 10, read).getTotal());
                assertThrows(HubException.class, () -> service.policy("foreign", saved.getId(), read));
                var request = new GateRunRequest();
                request.setTaskId(foreignSuite);
                assertThrows(HubException.class, () -> service.run("project", saved.getId(), "bad", request, write));
                request.setTaskId(candidate);
                request.setCommitSha("b".repeat(40));
                assertThrows(HubException.class, () -> service.run("project", saved.getId(), "wrong", request, write));
                request.setCommitSha("a".repeat(40));
                when(control.gateEvidence("test-token", "project", "candidate-child"))
                        .thenReturn(TaskRunVO.builder().status(TaskStatus.SUCCEEDED)
                                .checkpoint(Map.of("total", 2)).build())
                        .thenReturn(completion);
                assertThrows(HubException.class, () -> service.run("project", saved.getId(), "old", request, write));
                request.setMrId("25");
                request.setPipelineUrl("https://ci.example.test/jobs/123");
                var audit = service.run("project", saved.getId(), "request", request, write);
                assertEquals(GateStatus.FAIL, audit.getStatus());
                assertEquals(baseline, audit.getBaselineTaskId());
                assertEquals(4, audit.getRuleResults().size());
                assertEquals(List.of("flagged"), audit.getBadcaseSampleIds());
                assertEquals("a".repeat(40), service.audit("project", audit.getId(), read).getCommitSha());
                var summary = service.summary("project", read);
                assertEquals(0, summary.getPassed());
                assertEquals(1, summary.getTotal());
                assertThrows(HubException.class, () -> service.summary("foreign", read));
                assertEquals(0, service.summary("foreign", http("foreign", Permission.PROJECT_READ)).getTotal());

                // 保持策略、套件和基线一致，只改变候选证据，区分放行、退化与证据缺失。
                when(reports.find(eq("project"), eq("candidate-child"), eq("sut"), eq(2L), anyList()))
                        .thenReturn(Map.of(0, new GateEvidence(new BigDecimal("0.97"), 0, List.of())))
                        .thenReturn(Map.of(0, new GateEvidence(new BigDecimal("0.85"), 0, List.of())))
                        .thenReturn(Map.of());
                var approved = service.run("project", saved.getId(), "passed", request, write);
                assertEquals(GateStatus.PASS, approved.getStatus());
                assertEquals(approved.getId(), service.run("project", saved.getId(), "passed", request, write).getId());
                var regression = service.run("project", saved.getId(), "regression", request, write);
                assertEquals(GateStatus.FAIL, regression.getStatus());
                assertTrue(regression.getRuleResults().stream()
                        .anyMatch(rule -> "REGRESSION_LIMIT_EXCEEDED".equals(rule.getReason())));
                var missing = service.run("project", saved.getId(), "missing", request, write);
                assertEquals(GateStatus.FAIL, missing.getStatus());
                assertTrue(missing.getRuleResults().stream()
                        .anyMatch(rule -> "CURRENT_METRIC_MISSING".equals(rule.getReason())));
                assertEquals(1, service.summary("project", read).getPassed());
                assertThrows(HubException.class, () -> service.audit("foreign", approved.getId(),
                        http("foreign", Permission.PROJECT_READ)));

                policy.setEnabled(false);
                service.save("project", saved.getId(), policy, write);
                assertEquals(audit.getId(), service.run("project", saved.getId(), "request", request, write).getId());
                assertEquals(4, service.audits("project", 1, 10, read).getTotal());
                request.setMrId("26");
                var conflict = assertThrows(HubException.class,
                        () -> service.run("project", saved.getId(), "request", request, write));
                assertEquals(ErrorCode.CONFLICT, conflict.getErrorCode());

                var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
                var deliveries = new AtomicInteger();
                tx.executeWithoutResult(status -> store.deliver(audit, "target", deliveries::incrementAndGet));
                tx.executeWithoutResult(status -> store.deliver(audit, "target", deliveries::incrementAndGet));
                assertEquals(1, deliveries.get());
                try (var scoped = source.getConnection(); var command = scoped.createStatement()) {
                    var error = assertThrows(SQLException.class,
                            () -> command.execute("UPDATE gate_executions SET status='PASS'"));
                    assertEquals("23514", error.getSQLState());
                }
                assertTrue(audit.getRuleResults().stream().anyMatch(rule -> rule.getReason().equals("HARD_BLOCKER_VIOLATION")));
            } finally {
                assertTrue(schema.matches("it_gate_[a-f0-9]{32}"));
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 生成有实际绑定的套件。
     *
     * @param store 评测仓储。
     * @param name 测试名称。
     * @return 套件标识。
     */
    private String suite(EvaluationStore store, String name) {
        var template = new EvalSuiteRequest();
        template.setName(name);
        template.setDatasetId("dataset");
        template.setDatasetVersionId("version");
        template.setEvaluatorIds(List.of("quality"));
        return store.createSuite("project", template, "EVAL",
                List.of(new EvalMetricBinding("quality", "quality", "1.0.0", Map.of()))).getId();
    }

    /**
     * 创建真实评测与控制面子任务关联。
     *
     * @param store 评测仓储。
     * @param suite 固定套件。
     * @param name 测试评测名。
     * @return 评测标识。
     */
    private String evaluation(EvaluationStore store, String suite, String name) {
        var task = new EvalRunRequest();
        task.setName(name);
        task.setCommitSha("a".repeat(40));
        task.setSuiteId(suite);
        task.setSutIds(List.of("sut"));
        var run = store.reserve("project", "author", name, task, "a".repeat(64));
        store.link("project", run.getId(), "sut", name + "-child");
        return run.getId();
    }

    /**
     * 构造已通过项目过滤器的请求上下文。
     *
     * @param project 项目。
     * @param permission 真实权限。
     * @return 请求对象。
     */
    private MockHttpServletRequest http(String project, Permission permission) {
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", project);
        request.setAttribute("hub.authorizedPermission", permission);
        request.setAttribute("hub.subject", "member");
        return request;
    }
}
