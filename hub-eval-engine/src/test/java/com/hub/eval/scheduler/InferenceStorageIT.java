package com.hub.eval.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.analytics.ClickHouseClient;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 在专用 PostgreSQL 上验证 V1 至 V2 迁移、项目隔离及断点修订。 */
class InferenceStorageIT {

    /** 已发布修订重放只确认一次，领取代次提升后只允许重试失败样本。 */
    @Test
    void migratesAndPersistsProjectScopedCheckpoints() throws SQLException {
        String url = required("HUB_IT_PG_URL");
        String user = required("HUB_IT_PG_USERNAME");
        String password = required("HUB_IT_PG_PASSWORD");
        String schema = "it_d7_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            try {
                var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?")
                        + "currentSchema=" + schema, user, password);
                var migration = Flyway.configure().dataSource(source).defaultSchema(schema).schemas(schema)
                        .locations("classpath:db/migration").load();
                migration.migrate();
                assertThat(migration.migrate().migrationsExecuted).isZero();

                var jdbc = new NamedParameterJdbcTemplate(source);
                var registry = new SutRegistryMapper(jdbc, new ObjectMapper());
                var registration = new SutRegistrationRequest();
                registration.setName("D7");
                registration.setVersion("v1");
                registration.setAdapterId("http-rest");
                registration.setEndpoint(URI.create("https://example.invalid"));
                registration.setConfig(Map.of("responsePath", "$.prediction"));
                assertThat(registry.insert("project", "target", registration).getId()).isEqualTo("target");
                assertThat(registry.find("other", "target")).isEmpty();
                assertThat(registry.list("project", "", 0, 20)).hasSize(1);
                assertThat(registry.count("project", "")).isEqualTo(1);

                var mapper = new InferenceCheckpointMapper(jdbc);
                assertThat(mapper.begin("project", "task", 1)).isTrue();
                assertThat(mapper.save("project", "task", "ok", 1, true, 13, "{}")).isTrue();
                assertThat(mapper.save("project", "task", "retry", 1, false, 2, "{}")).isTrue();
                assertThat(mapper.completed("project", "task", List.of("ok", "retry"))).containsExactly("ok");
                assertThat(mapper.pending("project", "task")).hasSize(2);
                assertThat(mapper.pendingCount("project")).isEqualTo(2);
                assertThat(mapper.pendingCount("other")).isZero();
                mapper.published("project", "task", "ok", 1);
                mapper.published("project", "task", "retry", 1);
                assertThat(mapper.pending("project", "task")).isEmpty();
                assertThat(mapper.pendingCount("project")).isZero();

                assertThat(mapper.begin("project", "task", 2)).isTrue();
                assertThat(mapper.begin("project", "task", 1)).isFalse();
                assertThat(mapper.save("project", "task", "retry", 1, true, 7, "{}")).isFalse();
                assertThat(mapper.save("project", "task", "ok", 2, true, 7, "{}")).isFalse();
                assertThat(mapper.save("project", "task", "retry", 2, true, 7,
                        "{\"sample_id\":\"retry\",\"revision\":2}")).isTrue();
                mapper.published("project", "task", "retry", 1);
                assertThat(mapper.pending("project", "task")).singleElement().satisfies(row ->
                        assertThat(row).containsEntry("sample_id", "retry").containsEntry("revision", 2));
                assertThat(((Number) mapper.summary("project", "task").get("tokens")).longValue()).isEqualTo(22);
                assertThat(mapper.completed("other", "task", List.of("ok", "retry"))).isEmpty();
                verifyLostWriteReceipt(mapper);
            } finally {
                // 只删除本次测试刚刚创建的随机 Schema。
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 模拟分析库已收到写入但回执丢失，重启后从真实断点重放相同修订，不能再计费。
     *
     * @param mapper 已保存未确认修订的测试数据库。
     */
    private void verifyLostWriteReceipt(InferenceCheckpointMapper mapper) {
        var clickHouse = mock(ClickHouseClient.class);
        when(clickHouse.execute(anyString())).thenThrow(new IllegalStateException("写入回执丢失")).thenReturn("");
        var lease = TaskLeaseVO.builder().projectId("project").attempt(2)
                .task(TaskRunVO.builder().id("task").build()).build();
        var first = new InferenceResultStore(mapper, clickHouse, new ObjectMapper(), null);
        assertThatThrownBy(() -> first.flush(lease)).isInstanceOf(IllegalStateException.class);
        assertThat(mapper.pending("project", "task")).hasSize(1);

        var recovered = new InferenceResultStore(mapper, clickHouse, new ObjectMapper(), null);
        recovered.flush(lease);
        recovered.flush(lease);
        var statements = ArgumentCaptor.forClass(String.class);
        verify(clickHouse, times(2)).execute(statements.capture());
        assertThat(statements.getAllValues().getFirst()).isEqualTo(statements.getAllValues().getLast())
                .contains("retry").contains("revision");
        assertThat(mapper.pending("project", "task")).isEmpty();
        assertThat(((Number) mapper.summary("project", "task").get("tokens")).longValue()).isEqualTo(22);
    }

    /**
     * 读取专用集成环境变量，仅输出缺失的变量名。
     *
     * @param name 变量名。
     * @return 测试参数。
     */
    private String required(String name) {
        return Objects.requireNonNull(System.getenv(name), name + " 必须配置专用测试数据库");
    }
}
