package com.hub.eval.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.dto.eval.ArenaCreateRequest;
import com.hub.core.dto.eval.ArenaVoteRequest;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.service.registry.RuntimePluginCatalog;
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
import org.springframework.mock.web.MockHttpServletRequest;

/** 在隔离 PostgreSQL 中验证项目评测到盲测封箱的真实持久化。 */
class ArenaStorageIT {

    /** V3 迁移、幂等发题、独立投票、匿名和封箱前检查组成闭环。 */
    @Test
    void distributesAndClosesRealProjectBallots() throws Exception {
        String url = Objects.requireNonNull(System.getenv("HUB_IT_PG_URL"));
        String user = Objects.requireNonNull(System.getenv("HUB_IT_PG_USERNAME"));
        String password = Objects.requireNonNull(System.getenv("HUB_IT_PG_PASSWORD"));
        String schema = "it_arena_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            try {
                var dataSource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?")
                        + "currentSchema=" + schema, user, password);
                Flyway.configure().dataSource(dataSource).defaultSchema(schema).schemas(schema)
                        .locations("classpath:db/migration").load().migrate();
                var jdbc = new NamedParameterJdbcTemplate(dataSource);
                var mapper = new ObjectMapper();
                var registry = new SutRegistryMapper(jdbc, mapper);
                var store = new EvaluationStore(jdbc, mapper);
                var checkpoints = new InferenceCheckpointMapper(jdbc);
                var arena = new ArenaService(jdbc, store, registry, mock(RuntimePluginCatalog.class), mapper);

                register(registry, "first", "Private One");
                register(registry, "second", "Private Two");
                var request = new EvalSuiteRequest();
                request.setName("Fixture");
                request.setDatasetId("dataset");
                request.setDatasetVersionId("version");
                request.setEvaluatorIds(List.of("hub.metric.exact-match"));
                var suite = store.createSuite("project", request, "EVAL",
                        List.of(new EvalMetricBinding("hub.metric.exact-match", "hub.metric.exact-match", "1.0.0", Map.of())));
                var run = new EvalRunRequest();
                run.setName("Fixture");
                run.setSuiteId(suite.getId());
                run.setSutIds(List.of("first", "second"));
                var reserved = store.reserve("project", "author", "key", run, "9".repeat(64));
                assertThat(store.reserve("project", "author", "key", run, "9".repeat(64)).getId()).isEqualTo(reserved.getId());
                store.link("project", reserved.getId(), "first", "first-task");
                store.link("project", reserved.getId(), "second", "second-task");
                predict(checkpoints, store, "first-task", "correct from Private One");
                predict(checkpoints, store, "second-task", "other from Private Two");

                var admin = request("manager", Permission.EVAL_WRITE);
                var create = new ArenaCreateRequest();
                create.setEvaluationId(reserved.getId());
                create.setFirstSutId("first");
                create.setSecondSutId("second");
                create.setVotesRequired(2);
                create.setDimensions(List.of("相关性"));
                assertThat(arena.create("project", create, admin)).isEqualTo(1);
                assertThat(arena.create("project", create, admin)).isZero();
                var reviewer = request("reviewer-1", Permission.ARENA_REVIEW);
                var pair = arena.next("project", reviewer);
                assertThat(pair.getLeft() + pair.getRight()).doesNotContain("Private One", "Private Two");
                assertThat(arena.next("project", reviewer).getLeft()).isEqualTo(pair.getLeft());
                UUID pairId = UUID.fromString(pair.getId());
                assertThatThrownBy(() -> arena.result("project", pairId, admin)).isInstanceOf(HubException.class);
                var vote = new ArenaVoteRequest();
                vote.setScores(Map.of("相关性", java.math.BigDecimal.valueOf(4)));
                vote.setPreference(pair.getLeft().startsWith("correct") ? "LEFT" : "RIGHT");
                arena.vote("project", pairId, vote, reviewer);
                assertThat(arena.next("project", reviewer)).isNull();
                arena.vote("project", pairId, vote, reviewer);
                String original = vote.getPreference();
                vote.setPreference("TIE");
                assertThatThrownBy(() -> arena.vote("project", pairId, vote, reviewer)).isInstanceOf(HubException.class);
                assertThat(arena.queue("project", reserved.getId(), admin).getFirst().getVotes()).isEqualTo(1);
                vote.setPreference(original);

                var second = request("reviewer-2", Permission.ARENA_REVIEW);
                var other = arena.next("project", second);
                vote.setPreference(other.getLeft().startsWith("correct") ? "LEFT" : "RIGHT");
                arena.vote("project", pairId, vote, second);
                var result = arena.result("project", pairId, admin);
                assertThat(result.getFirstSutId()).isEqualTo("first");
                assertThat(result.getOutcome()).isEqualTo("FIRST");
                assertThat(result.getAgreement()).isEqualTo(1.0);
                assertThat(arena.next("project", second)).isNull();
            } finally {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 写入项目被测版本。
     *
     * @param registry 仓库。
     * @param id 项目标识。
     * @param name 受保护名称。
     */
    private void register(SutRegistryMapper registry, String id, String name) {
        var registration = new SutRegistrationRequest();
        registration.setName(name);
        registration.setVersion("private-version");
        registration.setAdapterId("http-rest");
        registration.setEndpoint(URI.create("https://fixture.invalid"));
        registration.setConfig(Map.of());
        registry.insert("project", id, registration);
    }

    /**
     * 记录聚合任务关联的真实行格式及题面。
     *
     * @param checkpoints 断点仓库。
     * @param store JSON 编码器。
     * @param task 控制面子任务标识。
     * @param answer 候选回答。
     */
    private void predict(InferenceCheckpointMapper checkpoints, EvaluationStore store, String task, String answer) {
        assertThat(checkpoints.begin("project", task, 1)).isTrue();
        String prediction = store.encode(Map.of("sutVersion", "private-version", "output", Map.of("text", answer)));
        assertThat(checkpoints.save("project", task, "sample", 1, true, 0,
                store.encode(Map.of("prediction_json", prediction)), "问题")).isTrue();
    }

    /**
     * 建立已通过控制面授权检查的服务请求。
     *
     * @param subject 真实用户标识。
     * @param permission 当前操作权限。
     * @return 请求上下文。
     */
    private MockHttpServletRequest request(String subject, Permission permission) {
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "project");
        request.setAttribute("hub.authorizedPermission", permission);
        request.setAttribute("hub.subject", subject);
        return request;
    }
}
