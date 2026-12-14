package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.controlplane.config.GovernanceSecurityConfiguration;
import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.config.MybatisPlusConfiguration;
import com.hub.controlplane.config.SessionDatabaseFailureFilter;
import com.hub.controlplane.config.SdkTokenProperties;
import com.hub.controlplane.config.TaskExecutionConfiguration;
import com.hub.controlplane.config.VaultProperties;
import com.hub.controlplane.controller.auth.AuthController;
import com.hub.controlplane.controller.auth.InternalAuthorizationController;
import com.hub.controlplane.controller.auth.SdkSessionController;
import com.hub.controlplane.controller.common.ApiExceptionHandler;
import com.hub.controlplane.controller.credential.CredentialController;
import com.hub.controlplane.controller.project.OverviewController;
import com.hub.controlplane.controller.project.ProjectController;
import com.hub.controlplane.controller.registry.InternalReferenceController;
import com.hub.controlplane.controller.registry.PluginController;
import com.hub.controlplane.controller.task.InternalTaskController;
import com.hub.controlplane.controller.task.TaskController;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.auth.LoginThrottleService;
import com.hub.controlplane.service.auth.SdkTokenService;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.credential.CredentialCipher;
import com.hub.controlplane.service.impl.auth.AccountServiceImpl;
import com.hub.controlplane.service.impl.credential.CredentialServiceImpl;
import com.hub.controlplane.service.impl.project.OverviewServiceImpl;
import com.hub.controlplane.service.impl.project.ProjectServiceImpl;
import com.hub.controlplane.service.impl.project.QuotaServiceImpl;
import com.hub.controlplane.service.project.QuotaReservationAdmission;
import com.hub.controlplane.service.impl.registry.PluginServiceImpl;
import com.hub.controlplane.service.impl.task.TaskServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.registry.PluginCatalogService;
import com.hub.controlplane.service.registry.PluginSchemaValidator;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.enums.TaskType;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 专用 PostgreSQL 上验证真实 HTTP、持久化会话、RBAC、并发预占和追加审计，不使用内存数据库。 */
@SpringBootTest(
        classes = GovernanceHttpIT.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "hub.clients.enabled=false",
            // 本测试在上下文关闭前删除专用 Schema，避免整分钟清理线程与拆库并发。
            "spring.session.jdbc.cleanup-cron=-",
            "hub.governance.secure-cookies=false",
            "hub.governance.self-registration-enabled=true",
            "hub.governance.bootstrap-enabled=true",
            "hub.governance.bootstrap-username=root-admin",
            "hub.governance.bootstrap-name=测试管理员",
            "hub.governance.bootstrap-email=admin@example.test",
            "hub.governance.bootstrap-password=Only-for-integration-tests-2026",
            "management.endpoint.health.group.readiness.include=readinessState,db",
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,"
                    + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                    + "org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration,"
                    + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"
        })
@ActiveProfiles("middleware")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GovernanceHttpIT {

    /** 仅对控制面应用池注入测试套接字，独立 JDBC 观察连接始终直连。 */
    private static final boolean NETWORK_CUT = Boolean.parseBoolean(System.getenv("HUB_IT_NETWORK_CUT"));

    /** 测试专用初始密码，不进入响应。 */
    private static final String PASSWORD = "Only-for-integration-tests-2026";

    /** 每次运行独立且可校验的临时 Schema。 */
    private static final String SCHEMA =
            "it_f2_http_" + UUID.randomUUID().toString().replace("-", "");

    /** 测试专用服务密钥，不是部署凭证。 */
    private static final String SERVICE_TOKEN = "test-service-token-" + UUID.randomUUID();

    /** 加工服务使用不同凭证，以实际服务边界验证领取及回报。 */
    private static final String PIPELINE_SERVICE_TOKEN = "test-pipeline-token-" + UUID.randomUUID();

    /** JSON 映射器。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 当前测试服务随机端口。 */
    @LocalServerPort
    private int port;

    /** 每个测试独立的管理员浏览器会话。 */
    private HttpClient admin;

    /** 下游目录边界使用测试声明，实际发现逻辑及 Feign 网络另有独立测试。 */
    @MockitoBean
    private PipelineClient pipeline;

    /** 本场景未安装评测插件。 */
    @MockitoBean
    private EvaluationClient evaluation;

    /** 仅本测试上下文的可轮换密钥环。 */
    @Autowired
    private VaultProperties vault;

    /** 本地测试上下文的 SDK 令牌授权。 */
    @Autowired
    private SdkTokenProperties sdkTokens;

    /** 真实队列映射代理，用于验证数据库竞争者锁行为。 */
    @Autowired
    private TaskMapper taskMapper;

    /** 使用与业务相同的数据源和事务管理器。 */
    @Autowired
    private PlatformTransactionManager transactionManager;

    /** 实际应用连接池，供隔离压测观测连接借用等待。 */
    @Autowired
    private HikariDataSource pool;

    /** 当前应用上下文注册的池借用次数、耗时和超时指标。 */
    @Autowired
    private MeterRegistry metrics;

    /** 读取运行中的真实预占并发上限，避免报告与启动参数脱节。 */
    @Autowired
    private GovernanceProperties governance;

    /**
     * 只在显式配置的专用测试数据库创建随机 Schema。
     *
     * @param registry 动态测试配置。
     * @throws SQLException 测试数据库不可用。
     */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws SQLException {
        String url =
                Objects.requireNonNull(
                        System.getenv("HUB_IT_PG_URL"),
                        "database-it requires dedicated HUB_IT_PG_URL");
        String user =
                Objects.requireNonNull(
                        System.getenv("HUB_IT_PG_USERNAME"),
                        "database-it requires HUB_IT_PG_USERNAME");
        String password =
                Objects.requireNonNull(
                        System.getenv("HUB_IT_PG_PASSWORD"),
                        "database-it requires HUB_IT_PG_PASSWORD");

        try (var connection = DriverManager.getConnection(url, user, password);
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA \"" + SCHEMA + "\"");
        }
        registry.add(
                "spring.datasource.url",
                () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA
                        + (NETWORK_CUT ? "&socketFactory=" + DrillSocketFactory.class.getName() : ""));
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
        int size = Integer.parseInt(System.getenv().getOrDefault("HUB_IT_STAIR_POOL", "5"));
        assertTrue(size >= 2 && size <= 32, "阶梯压测连接池须在 2 到 32 之间");
        registry.add("HUB_CONTROL_DB_POOL_SIZE", () -> size);
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET application_name = '" + SCHEMA + "'");
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add(
                "hub.governance.service-tokens.hub-pipeline", () -> PIPELINE_SERVICE_TOKEN);
        registry.add(
                "hub.governance.service-tokens.hub-eval-engine", () -> SERVICE_TOKEN);
    }

    /**
     * 每个场景均通过真实登录接口取得会话，独立使用本次测试 Schema 的限流窗口。
     *
     * @throws Exception HTTP 调用失败。
     */
    @BeforeEach
    void loginAdministrator() throws Exception {
        // 所有场景共用一个管理员，避免先执行的场景消耗后续场景的每分钟登录次数。
        try (var database = connection(); var statement = database.createStatement()) {
            statement.executeUpdate("DELETE FROM auth_login_attempts");
        }
        vault.setEnabled(true);
        vault.setActiveKeyId("v1");
        vault.setKeys(
                new HashMap<>(
                        Map.of(
                                "v1",
                                Base64.getEncoder().encodeToString(new byte[32]),
                                "v2",
                                Base64.getEncoder()
                                        .encodeToString(
                                                "12345678901234567890123456789012"
                                                        .getBytes(StandardCharsets.UTF_8)))));
        when(pipeline.plugins(PIPELINE_SERVICE_TOKEN)).thenReturn(List.of(descriptor("Fixture")));
        when(evaluation.plugins(SERVICE_TOKEN)).thenReturn(List.of());
        admin = browser();
        login(admin, "root-admin");
    }

    /**
     * 真实 Cookie 会话防固定、CSRF 轮换、退出失效及伪造身份拒绝。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void realSessionRequiresCsrfAndInvalidatesOldCookies() throws Exception {
        var anonymous = browser();
        expect(401, send(anonymous, "GET", "/api/v1/auth/me", null, false, false));
        String oldCookie = cookies(anonymous);
        String oldCsrf = csrf(anonymous);
        expect(
                403,
                send(
                        anonymous,
                        "POST",
                        "/api/v1/auth/login",
                        Map.of("username", "root-admin", "password", PASSWORD),
                        false,
                        false));
        expect(
                200,
                send(
                        anonymous,
                        "POST",
                        "/api/v1/auth/login",
                        Map.of("username", "root-admin", "password", PASSWORD),
                        true,
                        false));
        assertNotEquals(oldCsrf, csrf(anonymous));
        assertNotEquals(oldCookie, cookies(anonymous));
        var replay =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(uri("/api/v1/auth/me"))
                                        .header("Cookie", oldCookie)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        expect(401, replay);
        var forged =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(uri("/api/v1/projects"))
                                        .header("X-User-Id", "root-admin")
                                        .header("X-Roles", "PROJECT_ADMIN")
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        expect(401, forged);
        expect(204, send(anonymous, "POST", "/api/v1/auth/logout", null, true, false));
        expect(401, send(anonymous, "GET", "/api/v1/auth/me", null, false, false));
    }

    /**
     * 真实 PostgreSQL 持久化普通账号及注册限流计数，并验证新账号登录权限。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void selfRegistrationPersistsAccountAndCountsConflicts() throws Exception {
        var anonymous = browser();
        String username = "signup-" + UUID.randomUUID();
        String email = username + "@example.test";
        var invitation = expect(201, send(admin, "POST", "/api/v1/users/registration-invitations",
                Map.of("email", email), true, false));
        var values = Map.of(
                "username", username,
                "name", "注册用户",
                "email", email,
                "password", PASSWORD,
                "invitationCode", invitation.path("code").asText());
        String path = "/api/v1/auth/register";

        expect(401, send(anonymous, "GET", "/api/v1/auth/me", null, false, false));
        var wrongEmail = new HashMap<>(values);
        wrongEmail.put("email", "different@example.test");
        expect(403, send(anonymous, "POST", path, wrongEmail, true, false));
        var account = expect(201, send(anonymous, "POST", path, values, true, false));
        assertEquals(0, account.path("permissions").size());

        for (int attempt = 0; attempt < 8; attempt++) {
            expect(403, send(anonymous, "POST", path, values, true, false));
        }
        expect(429, send(anonymous, "POST", path, values, true, false));

        login(anonymous, username);
        var projects = expect(200, send(anonymous, "GET", "/api/v1/projects", null, false, false));
        assertEquals(0, projects.path("total").asInt(-1));
        expect(403, send(anonymous, "POST", "/api/v1/users/registration-invitations",
                Map.of("email", email), true, false));
    }

    /**
     * 校验部署令牌沿用真实会话与 CSRF，失效授权不能换取新会话。
     *
     * @throws Exception HTTP 请求或令牌摘要计算失败。
     */
    @Test
    void exchangesSdkTokenForRealBoundAccount() throws Exception {
        String value = "fixture." + "a".repeat(40);
        String subject = expect(200, send(admin, "GET", "/api/v1/auth/me", null, false, false)).path("id").asText();
        var grant = new SdkTokenProperties.Grant();
        grant.setSubjectId(subject);
        grant.setSha256(HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))));
        grant.setExpiresAt(Instant.now().plusSeconds(600));
        var previous = sdkTokens.getTokens();
        sdkTokens.setTokens(Map.of("fixture", grant));
        try {
            var client = browser();
            expect(401, send(client, "GET", "/api/v1/auth/me", null, false, false));
            String priorCsrf = csrf(client);
            URI exchange = uri("/api/v1/auth/token/session");
            expect(403, client.send(HttpRequest.newBuilder(exchange).header("Authorization", "Bearer " + value)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()));
            var invalid = client.send(HttpRequest.newBuilder(exchange).header("Authorization", "Bearer fixture." + "b".repeat(40))
                    .header("X-XSRF-TOKEN", priorCsrf).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            expect(401, invalid);
            assertFalse(invalid.body().contains(value));
            var accepted = client.send(HttpRequest.newBuilder(exchange).header("Authorization", "Bearer " + value)
                    .header("X-XSRF-TOKEN", priorCsrf).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(subject, expect(200, accepted).path("id").asText());
            assertNotEquals(priorCsrf, csrf(client));
            assertEquals(subject, expect(200, send(client, "GET", "/api/v1/auth/me", null, false, false)).path("id").asText());

            grant.setExpiresAt(Instant.now().minusSeconds(1));
            var expired = browser();
            expect(401, send(expired, "GET", "/api/v1/auth/me", null, false, false));
            expect(401, expired.send(HttpRequest.newBuilder(exchange).header("Authorization", "Bearer " + value)
                    .header("X-XSRF-TOKEN", csrf(expired)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString()));
        } finally {
            sdkTokens.setTokens(previous);
        }
    }

    /**
     * 并发读取两个项目，验证会话与指标不串用，并记录接口样本延迟。
     *
     * @throws Exception HTTP 或数据库操作失败。
     */
    @Test
    void samplesOperationsUnderConcurrentReads() throws Exception {
        var first = project();
        var second = project();
        when(evaluation.pendingAnalytics(eq(first),
                anyString())).thenReturn(105L);
        int concurrency = 4;
        int requests = 32;
        var timings = new ArrayList<Long>();
        try (var pool = Executors.newFixedThreadPool(concurrency)) {
            var queries = new ArrayList<Future<Long>>();
            for (int index = 0; index < requests; index++) {
                boolean alarm = index % 2 == 0;
                String path = "/api/v1/projects/" + (alarm ? first : second) + "/operations";
                queries.add(pool.submit(() -> {
                    long start = System.nanoTime();
                    var snapshot = expect(200, send(admin, "GET", path, null, false, false));
                    assertEquals(alarm ? 105L : 0L, snapshot.required("pendingAnalytics").asLong());
                    assertEquals(alarm ? 1 : 0, snapshot.required("alerts").size());
                    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                }));
            }
            for (var query : queries) {
                timings.add(query.get(30, TimeUnit.SECONDS));
            }
        }
        timings.sort(Long::compareTo);
        System.out.printf("Project operations requests=%d concurrency=%d p95=%dms%n",
                requests, concurrency, timings.get((int) Math.ceil(requests * 0.95) - 1));
    }

    /**
     * 组织管理员无项目越权特权，角色修改立即影响已有会话。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void projectsAreIsolatedAndRolesApplyToExistingSessions() throws Exception {
        String project = project();
        String name = newUser();
        var member = browser();
        login(member, name);
        var other =
                expect(
                                200,
                                send(
                                        member,
                                        "POST",
                                        "/api/v1/projects",
                                        Map.of("name", "另一个项目", "description", ""),
                                        true,
                                        false))
                        .get("id")
                        .asText();
        expect(403, send(admin, "GET", "/api/v1/projects/" + other, null, false, false));
        expect(403, send(member, "GET", "/api/v1/projects/" + project, null, false, false));
        String operations = "/api/v1/projects/" + project + "/operations";
        expect(403, send(member, "GET", operations, null, false, false));
        var sample = expect(200, send(admin, "GET", operations, null, false, false));
        assertEquals(0, sample.get("tasks").get("finished").asLong());
        assertEquals(0, sample.get("tasks").get("queued").asLong());
        assertEquals(0, sample.get("alerts").size());
        var added =
                expect(
                        200,
                        send(
                                admin,
                                "POST",
                                "/api/v1/projects/" + project + "/members",
                                Map.of("email", name + "@example.test", "role", "DEVELOPER"),
                                true,
                                false));
        String id = added.get("id").asText();
        expect(403, send(member, "GET", operations, null, false, false));
        expect(200, send(member, "GET", "/api/v1/projects/" + project, null, false, false));
        expect(
                403,
                send(
                        member,
                        "PUT",
                        "/api/v1/projects/" + project,
                        Map.of("name", "越权", "description", ""),
                        true,
                        false));
        expect(
                403,
                send(
                        member,
                        "POST",
                        "/api/v1/users",
                        Map.of(
                                "username",
                                "forged",
                                "name",
                                "伪造",
                                "email",
                                "x@example.test",
                                "password",
                                PASSWORD,
                                "projectCreator",
                                true),
                        true,
                        false));
        expect(
                200,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + project + "/members/" + id,
                        Map.of("role", "VIEWER"),
                        true,
                        false));
        var view =
                expect(200, send(member, "GET", "/api/v1/projects/" + project, null, false, false));
        assertEquals("VIEWER", view.get("role").asText());
        assertEquals(1, view.get("permissions").size());
        expect(
                403,
                send(
                        member,
                        "GET",
                        "/api/v1/projects/" + project + "/audit-events",
                        null,
                        false,
                        false));
        expect(400, send(admin, "GET", "/api/v1/projects?page=0", null, false, false));
        expect(
                400,
                send(
                        admin,
                        "POST",
                        "/api/v1/projects",
                        Map.of("name", " ", "description", ""),
                        true,
                        false));
    }

    /**
     * 同一会话升权后可查看监控，降权后立即失去监控权限，移除成员不使登录失效。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void revokesOperationsOnExistingSession() throws Exception {
        String name = newUser();
        var member = browser();
        login(member, name);
        String project = "/api/v1/projects/" + project();
        String operations = project + "/operations";
        var added = expect(200, send(admin, "POST", project + "/members",
                Map.of("email", name + "@example.test", "role", "DEVELOPER"), true, false));
        String membership = project + "/members/" + added.required("id").asText();
        expect(403, send(member, "GET", operations, null, false, false));
        expect(200, send(admin, "PUT", membership, Map.of("role", "PROJECT_ADMIN"), true, false));
        var response = send(member, "GET", operations, null, false, false);
        expect(200, response);
        assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        expect(200, send(admin, "PUT", membership, Map.of("role", "VIEWER"), true, false));
        expect(403, send(member, "GET", operations, null, false, false));
        expect(200, send(member, "GET", project, null, false, false));
        expect(204, send(admin, "DELETE", membership, null, true, false));
        expect(403, send(member, "GET", project, null, false, false));
        expect(403, send(member, "GET", operations, null, false, false));
        // 证明拒绝来自成员关系变化，而非会话整体失效。
        expect(200, send(member, "GET", "/api/v1/auth/me", null, false, false));
    }

    /**
     * 最后管理员不能被删除或降级；归档保留审计并停止资源访问。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void lastAdministratorAndArchiveHistoryAreProtected() throws Exception {
        String project = project();
        String id =
                expect(200, send(admin, "GET", "/api/v1/auth/me", null, false, false))
                        .get("id")
                        .asText();
        expect(
                409,
                send(
                        admin,
                        "DELETE",
                        "/api/v1/projects/" + project + "/members/" + id,
                        null,
                        true,
                        false));
        expect(
                409,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + project + "/members/" + id,
                        Map.of("role", "VIEWER"),
                        true,
                        false));
        expect(
                200,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + project,
                        Map.of("name", "更新项目", "description", "说明"),
                        true,
                        false));
        expect(204, send(admin, "DELETE", "/api/v1/projects/" + project, null, true, false));
        expect(404, send(admin, "GET", "/api/v1/projects/" + project, null, false, false));
        var audits =
                expect(
                        200,
                        send(
                                admin,
                                "GET",
                                "/api/v1/projects/" + project + "/audit-events",
                                null,
                                false,
                                false));
        assertTrue(audits.get("items").size() >= 3);
        assertTrue(audits.toString().contains("PROJECT_ARCHIVED"));
    }

    /**
     * 预占要求服务凭证及原会话 CSRF，重放不重复扣减，结算只能执行一次。
     *
     * @throws Exception HTTP 或数据库调用失败。
     */
    @Test
    void quotaReservationAndSettlementAreAuthenticatedAndIdempotent() throws Exception {
        String project = project();
        String root = "/internal/v1/projects/" + project + "/quota-reservations";
        expect(
                200,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + project + "/quota",
                        Map.of("storageLimitBytes", 100, "monthlyTokenLimit", 100),
                        true,
                        false));
        var body =
                Map.of(
                        "requestKey",
                        "submit",
                        "storageBytes",
                        10,
                        "tokens",
                        20,
                        "permission",
                        "EVAL_WRITE");
        expect(403, send(admin, "POST", root, body, true, false));
        expect(403, send(admin, "POST", root, body, false, true));
        var first = expect(200, send(admin, "POST", root, body, true, true));
        String id = first.get("id").asText();
        assertEquals(
                id, expect(200, send(admin, "POST", root, body, true, true)).get("id").asText());
        expect(
                409,
                send(
                        admin,
                        "POST",
                        root,
                        Map.of(
                                "requestKey",
                                "submit",
                                "storageBytes",
                                10,
                                "tokens",
                                21,
                                "permission",
                                "EVAL_WRITE"),
                        true,
                        true));
        expect(
                429,
                send(
                        admin,
                        "POST",
                        root,
                        Map.of(
                                "requestKey",
                                "too-large",
                                "storageBytes",
                                91,
                                "tokens",
                                0,
                                "permission",
                                "EVAL_WRITE"),
                        true,
                        true));
        expect(409, send(admin, "DELETE", "/api/v1/projects/" + project, null, true, false));
        var usage =
                expect(
                        200,
                        send(
                                admin,
                                "GET",
                                "/api/v1/projects/" + project + "/quota",
                                null,
                                false,
                                false));
        assertEquals(10, usage.get("storageReservedBytes").asLong());
        assertEquals(20, usage.get("monthlyTokensReserved").asLong());
        expect(
                429,
                send(
                        admin,
                        "POST",
                        root + "/" + id + "/settle",
                        Map.of("storageBytes", 11, "tokens", 0),
                        true,
                        true));
        expect(
                200,
                send(
                        admin,
                        "POST",
                        root + "/" + id + "/settle",
                        Map.of("storageBytes", 3, "tokens", 4),
                        true,
                        true));
        expect(
                200,
                send(
                        admin,
                        "POST",
                        root + "/" + id + "/settle",
                        Map.of("storageBytes", 3, "tokens", 4),
                        true,
                        true));
        expect(
                409,
                send(
                        admin,
                        "POST",
                        root + "/" + id + "/settle",
                        Map.of("storageBytes", 3, "tokens", 5),
                        true,
                        true));
        var settled =
                expect(
                        200,
                        send(
                                admin,
                                "GET",
                                "/api/v1/projects/" + project + "/quota",
                                null,
                                false,
                                false));
        assertEquals(3, settled.get("storageUsedBytes").asLong());
        assertEquals(4, settled.get("monthlyTokensUsed").asLong());
        assertEquals(0, settled.get("storageReservedBytes").asLong());
        expect(
                429,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + project + "/quota",
                        Map.of("storageLimitBytes", 2, "monthlyTokenLimit", 100),
                        true,
                        false));
    }

    /**
     * 持有多个项目的行锁，避免单项目事务外排队掩盖连接池等待。释放后分项目核对同键幂等性。
     *
     * @throws Exception 锁、连接池或真实 HTTP 行为异常。
     */
    @Test
    void distinguishesProjectLockFromPoolQueue() throws Exception {
        var projects = new ArrayList<String>();
        for (int index = 0; index <= pool.getMaximumPoolSize(); index++) {
            projects.add(project());
        }
        String project = projects.getFirst();
        try (var observer = connection();
                var probe = new PoolContentionProbe(observer, SCHEMA, pool, metrics);
                var executor = Executors.newVirtualThreadPerTaskExecutor();
                var blocker = connection()) {
            blocker.setAutoCommit(false);
            var requests = new ArrayList<Future<String>>();
            boolean observed = false;
            String initialVersion = null;
            try (var statement = blocker.prepareStatement(
                    "SELECT xmin::text FROM projects WHERE project_id = ? FOR UPDATE")) {
                for (String target : projects) {
                    statement.setString(1, target);
                    try (var result = statement.executeQuery()) {
                        assertTrue(result.next());
                        if (target.equals(project)) {
                            initialVersion = result.getString(1);
                        }
                    }
                }
                for (String target : projects) {
                    requests.add(executor.submit(() -> reserveTokens(admin, target, "same-key")));
                    requests.add(executor.submit(() -> reserveTokens(admin, target, "same-key")));
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (System.nanoTime() < deadline) {
                    if (probe.sample()) {
                        observed = true;
                        break;
                    }
                    Thread.sleep(15);
                }
            } finally {
                // 先解锁再等待 HTTP 请求，异常时也不能让工作线程等待事务退出。
                blocker.rollback();
            }
            var ids = new HashSet<String>();
            for (int index = 0; index < projects.size(); index++) {
                String target = projects.get(index);
                String id = requests.get(index * 2).get(15, TimeUnit.SECONDS);
                assertEquals(id, requests.get(index * 2 + 1).get(15, TimeUnit.SECONDS));
                assertTrue(ids.add(id));
                settleTokens(admin, target, id);
                checkUsage(target, 1);
                checkSettlementAudits(target, id, 1);
            }
            // 只有 Token 发生变化，项目行锁仍然生效，但不应再物理更新同一行的存储总量。
            try (var statement = observer.prepareStatement("SELECT xmin::text FROM projects WHERE project_id = ?")) {
                statement.setString(1, project);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(initialVersion, result.getString(1));
                }
            }
            var summary = probe.summary();
            assertTrue(observed, "未能同时观测到项目行锁和连接池排队");
            assertEquals(0L, summary.get("acquireTimeouts"));
            System.out.println("CONTROL_BLOCKED " + JSON.writeValueAsString(summary));
        }
    }

    /**
     * 六个不同的幂等键抢最后一份预算。预占锁未释放时仍能并行重放结算，实际用量只能入账一次。
     *
     * @throws Exception 配额超发、锁不兼容、审计或 HTTP 响应异常。
     */
    @Test
    void serializesReservationsButAllowsTokenSettlement() throws Exception {
        String project = project();
        String root = "/internal/v1/projects/" + project + "/quota-reservations";
        var limits = Map.of("storageLimitBytes", 100, "monthlyTokenLimit", 2);
        expect(200, send(admin, "PUT", "/api/v1/projects/" + project + "/quota", limits, true, false));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var blocker = connection()) {
            var attempts = new ArrayList<Future<HttpResponse<String>>>();
            var start = new CountDownLatch(1);
            for (int i = 0; i < 6; i++) {
                var body = Map.of("requestKey", "race-" + i, "storageBytes", 0, "tokens", 2, "permission", "EVAL_WRITE");
                attempts.add(executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return send(admin, "POST", root, body, true, true);
                }));
            }
            start.countDown();
            var accepted = new ArrayList<String>();
            for (var attempt : attempts) {
                var response = attempt.get(15, TimeUnit.SECONDS);
                if (response.statusCode() == 200) {
                    accepted.add(expect(200, response).required("id").asText());
                } else {
                    assertEquals("QUOTA_EXCEEDED", expect(429, response).required("code").asText());
                }
            }
            assertEquals(1, accepted.size());
            String id = accepted.getFirst();
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("SELECT 1 FROM projects WHERE project_id=? FOR NO KEY UPDATE")) {
                lock.setString(1, project);
                try (var rows = lock.executeQuery()) {
                    assertTrue(rows.next());
                }
                var replays = new ArrayList<Future<Void>>();
                for (int i = 0; i < 6; i++) {
                    replays.add(executor.submit(() -> {
                        settleTokens(admin, project, id);
                        return null;
                    }));
                }
                for (var replay : replays) {
                    replay.get(5, TimeUnit.SECONDS);
                }
            } finally {
                blocker.rollback();
            }
            var conflict = Map.of("storageBytes", 0, "tokens", 2);
            expect(409, send(admin, "POST", root + "/" + id + "/settle", conflict, true, true));
            checkUsage(project, 1);
            checkSettlementAudits(project, id, 1);
        }
    }

    /**
     * 在结算事务最后写审计时主动断开当前测试连接。旧事务完整回滚后，原会话重试并重放只入账一次。
     *
     * @throws Exception 故障未触发、错误泄漏、部分提交或重试不幂等。
     */
    @Test
    void recoversQuotaAfterDatabaseDisconnect() throws Exception {
        String project = project();
        String root = "/internal/v1/projects/" + project + "/quota-reservations";
        var body = Map.of("requestKey", "disconnect", "storageBytes", 10, "tokens", 2, "permission", "EVAL_WRITE");
        String id = expect(200, send(admin, "POST", root, body, true, true)).required("id").asText();
        String path = root + "/" + id + "/settle";
        var actual = Map.of("storageBytes", 5, "tokens", 1);

        // 触发器只存在于本轮随机 Schema，且只能断开带本轮应用标记的当前连接。序列不随事务回滚。
        try (var db = connection(); var sql = db.createStatement()) {
            assertEquals(SCHEMA, db.getSchema());
            sql.execute("CREATE SEQUENCE it_disconnect_count");
            sql.execute("""
                    CREATE FUNCTION it_disconnect() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF current_setting('application_name') = current_schema()
                                AND NEW.action = 'QUOTA_SETTLED' AND NEW.resource_id = TG_ARGV[0] THEN
                            PERFORM nextval('it_disconnect_count');
                            PERFORM pg_terminate_backend(pg_backend_pid());
                        END IF;
                        RETURN NEW;
                    END
                    $$
                    """);
            // 仅允许本笔由服务生成的规范 UUID 进入触发器参数。
            var reservation = UUID.fromString(id);
            sql.execute("""
                    CREATE TRIGGER it_disconnect BEFORE INSERT ON project_audit_events
                    FOR EACH ROW EXECUTE FUNCTION it_disconnect('%s')
                    """.formatted(reservation));
            try {
                var failure = expect(503, send(admin, "POST", path, actual, true, true));
                assertEquals("SERVICE_UNAVAILABLE", failure.required("code").asText());
                assertFalse(failure.toString().contains("it_disconnect"));
                try (var result = sql.executeQuery("SELECT is_called FROM it_disconnect_count")) {
                    assertTrue(result.next() && result.getBoolean(1));
                }
            } finally {
                sql.execute("DROP TRIGGER it_disconnect ON project_audit_events");
                sql.execute("DROP FUNCTION it_disconnect()");
                sql.execute("DROP SEQUENCE it_disconnect_count");
            }
        }

        var quotaPath = "/api/v1/projects/" + project + "/quota";
        var before = expect(200, send(admin, "GET", quotaPath, null, false, false));
        assertEquals(0, before.required("storageUsedBytes").longValue());
        assertEquals(0, before.required("monthlyTokensUsed").longValue());
        assertEquals(10, before.required("storageReservedBytes").longValue());
        assertEquals(2, before.required("monthlyTokensReserved").longValue());
        checkSettlementAudits(project, id, 0);
        assertEquals(id, expect(200, send(admin, "POST", root, body, true, true)).required("id").asText());
        assertTrue(expect(200, send(admin, "POST", path, actual, true, true)).required("settled").asBoolean());
        // 独立演练脚本在首次成功与重放之间重启它创建的临时库。常规集成测试不会操作数据库进程。
        if (Boolean.parseBoolean(System.getenv("HUB_IT_WAIT_FOR_PG_RESTART"))) {
            awaitPostgresRestart();
        }
        assertTrue(expect(200, send(admin, "POST", path, actual, true, true)).required("settled").asBoolean());
        var after = expect(200, send(admin, "GET", quotaPath, null, false, false));
        assertEquals(5, after.required("storageUsedBytes").longValue());
        assertEquals(0, after.required("storageReservedBytes").longValue());
        checkUsage(project, 1);
        checkSettlementAudits(project, id, 1);
    }

    /**
     * 停库和主备切换须观察到新实例，应用断链须确认原实例始终未重启。
     *
     * @throws Exception 未观察到实例重新启动或无法重新连接。
     */
    private void awaitPostgresRestart() throws Exception {
        int outageSeconds = Integer.parseInt(System.getenv().getOrDefault("HUB_IT_OUTAGE_SECONDS", "0"));
        assertTrue(outageSeconds == 0 || outageSeconds >= 10 && outageSeconds <= 120);
        // 另建待结算预占，验证停库窗口中的写请求没有被后台延迟执行。
        String project = outageSeconds > 0 ? project() : null;
        String pending = outageSeconds > 0 ? reserveTokens(admin, project, "outage") : null;
        if (outageSeconds > 0) {
            try (var probe = browser()) {
                assertEquals("UP", expect(200, health(probe, "readiness")).required("status").asText());
            }
        }
        try (var alerts = NETWORK_CUT ? new AlertDeliveryDrill(port, project) : null) {
            exerciseDatabaseRecovery(project, pending, outageSeconds, alerts);
        }
    }

    /**
     * 执行指定故障，在应用重新就绪后核对业务和通知投递。
     *
     * @param project 专用项目，快速重启时为空。
     * @param pending 未结算预占，快速重启时为空。
     * @param outageSeconds 最短不可用时长。
     * @param alerts 仅应用断链演练使用的通知接收器。
     * @throws Exception 故障、业务恢复或通知核对失败。
     */
    private void exerciseDatabaseRecovery(
            String project,
            String pending,
            int outageSeconds,
            AlertDeliveryDrill alerts) throws Exception {
        String session = NETWORK_CUT
                ? ((CookieManager) admin.cookieHandler().orElseThrow()).getCookieStore().getCookies().stream()
                        .filter(cookie -> cookie.getName().equals("HUB_SESSION"))
                        .findFirst().orElseThrow().getValue()
                : null;
        var original = postgresStartTime();
        if (!NETWORK_CUT) {
            System.out.println("CONTROL_RESTART_READY");
        }
        if (outageSeconds > 0) {
            try {
                if (NETWORK_CUT) {
                    int closed = DrillSocketFactory.disconnect();
                    assertTrue(closed > 0, "未断开任何应用连接");
                    assertEquals(original, postgresStartTime());
                    System.out.println("CONTROL_NETWORK_CLOSED " + closed);
                }
                verifyUnavailable(project, pending, outageSeconds);
                if (NETWORK_CUT) {
                    alerts.sample(session, true, false);
                    alerts.sample(session, true, true);
                    assertEquals(original, postgresStartTime());
                }
            } finally {
                if (NETWORK_CUT) {
                    DrillSocketFactory.reconnect();
                } else {
                    System.out.println("CONTROL_OUTAGE_FINISHED");
                }
            }
        }
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(45)) {
            Thread.sleep(200);
            try {
                var observed = postgresStartTime();
                if (NETWORK_CUT) {
                    assertEquals(original, observed);
                } else if (!observed.isAfter(original)) {
                    continue;
                }
            } catch (SQLException unavailable) {
                // 停机窗口内允许观察连接失败，应用重新就绪后首次业务请求仍须直接成功。
                continue;
            }
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            System.out.println("CONTROL_RESTART_OBSERVED_MS " + elapsed);
            if (outageSeconds > 0) {
                awaitControlReadiness(start);
                String standby = System.getenv("HUB_IT_STANDBY_PORT");
                if (standby != null) {
                    // 从实际应用池验证连接目标与可写性，不以管理命令成功代替业务切换。
                    try (var db = pool.getConnection();
                            var sql = db.createStatement();
                            var result = sql.executeQuery("SELECT inet_server_port(), pg_is_in_recovery()")) {
                        assertTrue(result.next());
                        assertEquals(Integer.parseInt(standby), result.getInt(1));
                        assertFalse(result.getBoolean(2));
                    }
                    System.out.println("CONTROL_STANDBY_WRITABLE");
                }
                String path = "/api/v1/projects/" + project + "/quota";
                var usage = expect(200, send(admin, "GET", path, null, false, false));
                assertEquals(0, usage.required("monthlyTokensUsed").longValue());
                assertEquals(2, usage.required("monthlyTokensReserved").longValue());
                checkSettlementAudits(project, pending, 0);
                settleTokens(admin, project, pending);
                settleTokens(admin, project, pending);
                checkUsage(project, 1);
                checkSettlementAudits(project, pending, 1);
                long recovered = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                System.out.println("CONTROL_OUTAGE_RECOVERED_MS " + recovered);
                if (NETWORK_CUT) {
                    alerts.sample(session, false, false);
                }
            }
            return;
        }
        throw new AssertionError("未观察到临时 PostgreSQL 实例重启");
    }

    /**
     * 以无会话探针读取应用健康组，避免把业务登录状态混入就绪判定。
     *
     * @param probe 独立探针客户端。
     * @param group 存活或就绪组。
     * @return 原始健康响应。
     * @throws Exception 请求失败。
     */
    private HttpResponse<String> health(HttpClient probe, String group) throws Exception {
        return send(probe, "GET", "/actuator/health/" + group, null, false, false);
    }

    /**
     * 数据库主进程可连接时池内连接未必已经补齐，只轮询真实就绪端点，不重试业务写入。
     *
     * @param start 请求启动数据库的单调时钟起点。
     * @throws Exception 超出恢复时限或收到非预期响应。
     */
    private void awaitControlReadiness(long start) throws Exception {
        int rejected = 0;
        try (var probe = browser()) {
            while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(45)) {
                var response = health(probe, "readiness");
                if (response.statusCode() == 200) {
                    assertEquals("UP", expect(200, response).required("status").asText());
                    long ready = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    assertTrue(ready <= 45_000, "控制面就绪超时");
                    System.out.println("CONTROL_READY_MS " + ready);
                    System.out.println("CONTROL_READY_REJECTIONS " + rejected);
                    return;
                }
                assertEquals("DOWN", expect(503, response).required("status").asText());
                rejected++;
                Thread.sleep(200);
            }
        }
        throw new AssertionError("数据库恢复后控制面未在 45 秒内就绪");
    }

    /**
     * 外部脚本停库后反复并发读配额和提交结算，确认所有请求都在客户端超时前返回安全的不可用错误。
     *
     * @param project 新项目。
     * @param pending 停机前未结算的预占标识。
     * @param seconds 至少持续的停库秒数。
     * @throws Exception 没有实际停库、响应不符合约定或出现超时。
     */
    private void verifyUnavailable(String project, String pending, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!NETWORK_CUT) {
            Thread.sleep(200);
            try {
                postgresStartTime();
                assertTrue(System.nanoTime() < deadline, "未观察到临时数据库停机");
            } catch (SQLException unavailable) {
                assertTrue(unavailable.getSQLState().startsWith("08") || unavailable.getSQLState().startsWith("57P0"));
                break;
            }
        }
        var read = "/api/v1/projects/" + project + "/quota";
        var write = "/internal/v1/projects/" + project + "/quota-reservations/" + pending + "/settle";
        var body = Map.of("storageBytes", 0, "tokens", 1);
        int rounds = 0;
        long longest = 0;
        long begin = System.nanoTime();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var probe = browser()) {
            var readiness = executor.submit(() -> health(probe, "readiness"));
            assertEquals("UP", expect(200, health(probe, "liveness")).required("status").asText());
            do {
                long sent = System.nanoTime();
                var query = executor.submit(() -> send(admin, "GET", read, null, false, false));
                var settle = executor.submit(() -> send(admin, "POST", write, body, true, true));
                for (var request : List.of(query, settle)) {
                    var response = request.get(15, TimeUnit.SECONDS);
                    var failure = expect(503, response);
                    assertEquals("SERVICE_UNAVAILABLE", failure.required("code").asText());
                    assertEquals("持久化服务暂不可用", failure.required("message").asText());
                    assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
                }
                longest = Math.max(longest, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sent));
                rounds++;
                Thread.sleep(200);
            } while (rounds < 2 || System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(seconds));
            assertEquals("DOWN", expect(503, readiness.get(15, TimeUnit.SECONDS)).required("status").asText());
        }
        var result = Map.of(
                "observedMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin),
                "acquireTimeoutMs", pool.getConnectionTimeout(),
                "validationTimeoutMs", pool.getValidationTimeout(),
                "read503", rounds,
                "write503", rounds,
                "maxPairMs", longest);
        System.out.println("CONTROL_OUTAGE " + JSON.writeValueAsString(result));
    }

    /**
     * 查询当前配置所指向的数据库实例的启动时间。
     *
     * @return PostgreSQL 主进程启动时间。
     * @throws SQLException 实例暂时不可用。
     */
    private Instant postgresStartTime() throws SQLException {
        try (var db = connection();
                var sql = db.createStatement();
                var rows = sql.executeQuery("SELECT pg_postmaster_start_time()")) {
            assertTrue(rows.next());
            return rows.getTimestamp(1).toInstant();
        }
    }

    /**
     * 使用独立连接核对已提交的预占及结算审计，重放不能产生第二条预占事件。
     *
     * @param project 项目标识。
     * @param id 预占标识。
     * @param expected 预期结算事件数。
     * @throws SQLException 查询失败。
     */
    private void checkSettlementAudits(String project, String id, int expected) throws SQLException {
        try (var db = connection(); var statement = db.prepareStatement("""
                SELECT count(*) FILTER (WHERE e.action='QUOTA_RESERVED'),
                       count(*) FILTER (WHERE e.action='QUOTA_SETTLED')
                FROM project_audit_events e JOIN quota_reservations r
                    ON r.project_id=e.project_id AND r.reservation_id=e.resource_id AND r.subject_id=e.subject_id
                WHERE e.project_id=? AND e.resource_id=?
                """)) {
            statement.setString(1, project);
            statement.setString(2, id);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
                assertEquals(expected, rows.getInt(2));
            }
        }
    }

    /**
     * 四个写线程执行真实预占和结算，四个读线程同时读取同项目配额，验证账目与连接池状态。
     *
     * @throws Exception 持续读写、资源观测或最终对账失败。
     */
    @Test
    void measuresMixedQuotaTraffic() throws Exception {
        int seconds = Integer.parseInt(System.getenv().getOrDefault("HUB_IT_MIXED_SECONDS", "2"));
        assertTrue(seconds >= 1 && seconds <= 300, "混合负载时长应在 1 到 300 秒内");
        boolean staircase = System.getenv("HUB_IT_STAIR_POOL") != null;
        int users = staircase ? 32 : 8;
        var single = project();
        var separate = staircase ? List.<String>of() : List.of(project(), project(), project(), project());
        var clients = new ArrayList<HttpClient>();
        var subjects = new HashSet<String>();
        var names = new ArrayList<String>();
        try {
            for (int index = 0; index < users; index++) {
                String name = newUser();
                names.add(name);
                var client = browser();
                clients.add(client);
                login(client, name);
                var me = expect(200, send(client, "GET", "/api/v1/auth/me", null, false, false));
                assertTrue(subjects.add(me.required("id").asText()));
                addLoadMember(single, name, index);
                if (!staircase) {
                    addLoadMember(separate.get(index / 2), name, index);
                }
            }
            if (staircase) {
                // 使用独立项目预热。每档均从空账本开始，避免把历史记录累积混入并发差异。
                runMixedPhase(3, List.of(single), clients.subList(0, 8));
                for (int level : List.of(8, 16, 24, 32)) {
                    var project = project();
                    for (int i = 0; i < level; i++) {
                        addLoadMember(project, names.get(i), i);
                    }
                    var report = runMixedPhase(seconds, List.of(project), clients.subList(0, level));
                    System.out.println("CONTROL_STEP " + JSON.writeValueAsString(report));
                }
            } else {
                for (var projects : List.of(List.of(single), separate)) {
                    var report = runMixedPhase(seconds, projects, clients);
                    System.out.println("CONTROL_MIXED " + JSON.writeValueAsString(report));
                }
            }
        } finally {
            clients.forEach(HttpClient::close);
        }
    }

    /**
     * 通过真实管理员会话加入压测成员，授权过程不计入负载。
     *
     * @param project 本档项目。
     * @param name 已登录的账号名。
     * @param index 偶数写入，奇数只读。
     * @throws Exception 角色授予失败。
     */
    private void addLoadMember(String project, String name, int index) throws Exception {
        String role = index % 2 == 0 ? "EVALUATOR" : "VIEWER";
        var body = Map.of("email", name + "@example.test", "role", role);
        expect(200, send(admin, "POST", "/api/v1/projects/" + project + "/members", body, true, false));
    }

    /**
     * 固定并发和独立用户，分别让所有读写对访问同一项目，或让每对在独立项目中运行。
     *
     * @param seconds 此阶段的持续秒数。
     * @param projects 当前阶段的新项目列表。
     * @param clients 已确认主体互异的登录会话，偶数下标写入，奇数下标只读。
     * @return 核账成功后的汇总，不含用户信息。
     * @throws Exception 业务请求、采样或账目验证失败。
     */
    private Map<String, Object> runMixedPhase(int seconds, List<String> projects, List<HttpClient> clients)
            throws Exception {
        int workers = clients.size();
        int[] settled = new int[projects.size()];
        var ready = new CountDownLatch(workers);
        var start = new CountDownLatch(1);
        var reads = new ArrayList<Long>();
        var writes = new ArrayList<Long>();
        var admission = metrics.get("hub.quota.admission.wait").timer();
        long initialAdmitted = admission.count();
        double initialWait = admission.totalTime(TimeUnit.MILLISECONDS);
        try (var observer = connection();
                var probe = new PoolContentionProbe(observer, SCHEMA, pool, metrics);
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = new ArrayList<Future<List<Long>>>();
            for (int index = 0; index < workers; index++) {
                boolean write = index % 2 == 0;
                var client = clients.get(index);
                String project = projects.get(index / 2 % projects.size());
                requests.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return mixedRequests(client, project, write, seconds, workers / projects.size());
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            long began = System.nanoTime();
            start.countDown();
            try {
                while (requests.stream().anyMatch(request -> !request.isDone())) {
                    // 任何工作线程提前异常都立即停止整组，避免继续产生无效流量。
                    for (var request : requests) {
                        if (request.isDone()) {
                            request.get();
                        }
                    }
                    probe.sample();
                    Thread.sleep(25);
                }
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
                for (int index = 0; index < requests.size(); index++) {
                    var values = requests.get(index).get();
                    assertFalse(values.isEmpty());
                    if (index % 2 == 0) {
                        settled[index / 2 % projects.size()] += values.size();
                        writes.addAll(values);
                    } else {
                        reads.addAll(values);
                    }
                }
                var report = probe.summary();
                assertEquals(0L, report.get("acquireTimeouts"));
                assertTrue((long) report.get("acquisitions") > 0);
                for (int index = 0; index < projects.size(); index++) {
                    checkUsage(projects.get(index), settled[index]);
                }
                report.put("projects", projects.size());
                report.put("distinctUsers", clients.size());
                report.put("settledPerProject", settled);
                report.put("elapsedMs", elapsed);
                report.put("readers", workers / 2);
                report.put("writers", workers / 2);
                report.put("reads", reads.size());
                report.put("settlements", writes.size());
                int limit = governance.getReservationConcurrency();
                long admitted = admission.count() - initialAdmitted;
                assertEquals(limit == 0 ? 0 : writes.size(), admitted);
                report.put("reservationConcurrency", limit);
                report.put("meanAdmissionMs", admitted == 0 ? 0.0
                        : (admission.totalTime(TimeUnit.MILLISECONDS) - initialWait) / admitted);
                report.put("httpRequests", reads.size() + 2L * writes.size());
                reads.sort(Long::compareTo);
                writes.sort(Long::compareTo);
                report.put("readP95Ms", percentile(reads, 95));
                report.put("reserveAndSettleP95Ms", percentile(writes, 95));
                report.put("readP99Ms", percentile(reads, 99));
                report.put("reserveAndSettleP99Ms", percentile(writes, 99));
                return report;
            } finally {
                requests.forEach(request -> request.cancel(true));
            }
        }
    }

    /**
     * 单线程持续施压，写入耗时按完整预占和结算两次请求记录。
     *
     * @param client 此线程独享的已登录会话。
     * @param project 独立项目。
     * @param write 是否为写线程。
     * @param seconds 持续时间，单位秒。
     * @param reservationLimit 每个项目同时预占的 Token 上限。
     * @return 每次操作的纳秒耗时。
     * @throws Exception 任一请求、状态或计量不符合预期。
     */
    private List<Long> mixedRequests(
            HttpClient client,
            String project,
            boolean write,
            int seconds,
            int reservationLimit) throws Exception {
        var times = new ArrayList<Long>();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < end && !Thread.currentThread().isInterrupted()) {
            long began = System.nanoTime();
            if (write) {
                settleTokens(client, project, reserveTokens(client, project, UUID.randomUUID().toString()));
            } else {
                var path = "/api/v1/projects/" + project + "/quota";
                var quota = expect(200, send(client, "GET", path, null, false, false));
                long reserved = quota.required("monthlyTokensReserved").longValue();
                // 每个写线程至多持有一笔两 Token 预占。
                assertTrue(reserved >= 0 && reserved <= reservationLimit && reserved % 2 == 0);
            }
            times.add(System.nanoTime() - began);
        }
        return times;
    }

    /**
     * 通过服务身份和用户会话预占两枚 Token。
     *
     * @param client 申请人的会话。
     * @param project 项目标识。
     * @param key 幂等键。
     * @return 持久化的预占标识。
     * @throws Exception HTTP 或响应校验失败。
     */
    private String reserveTokens(HttpClient client, String project, String key) throws Exception {
        var body = Map.of("requestKey", key, "storageBytes", 0, "tokens", 2, "permission", "EVAL_WRITE");
        var path = "/internal/v1/projects/" + project + "/quota-reservations";
        return expect(200, send(client, "POST", path, body, true, true)).required("id").asText();
    }

    /**
     * 结算一枚 Token，释放另一枚的预占。
     *
     * @param client 原申请人的会话。
     * @param project 项目标识。
     * @param id 待结算的预占标识。
     * @throws Exception HTTP 或响应校验失败。
     */
    private void settleTokens(HttpClient client, String project, String id) throws Exception {
        var path = "/internal/v1/projects/" + project + "/quota-reservations/" + id + "/settle";
        var body = Map.of("storageBytes", 0, "tokens", 1);
        assertTrue(expect(200, send(client, "POST", path, body, true, true)).required("settled").asBoolean());
    }

    /**
     * 按成功结算笔数核对项目月账和剩余预占。
     *
     * @param project 演练项目。
     * @param expected 成功结算的 Token 总数。
     * @throws Exception 读取或核对失败。
     */
    private void checkUsage(String project, int expected) throws Exception {
        var quota = expect(200, send(admin, "GET", "/api/v1/projects/" + project + "/quota", null, false, false));
        assertEquals(expected, quota.required("monthlyTokensUsed").longValue());
        assertEquals(0, quota.required("monthlyTokensReserved").longValue());
    }

    /**
     * 按最近秩计算全部工作线程的耗时分位数。
     *
     * @param times 升序排列的非空纳秒耗时样本。
     * @param rank 百分位数。
     * @return 向上取整的毫秒数。
     */
    private static long percentile(List<Long> times, int rank) {
        return (long) Math.ceil(times.get((int) Math.ceil(times.size() * (rank / 100.0)) - 1) / 1_000_000.0);
    }

    /**
     * 两个并发请求竞争同一项目余额时只有一个能成功，验证真实行锁而非模拟顺序。
     *
     * @throws Exception 并发请求失败。
     */
    @Test
    void concurrentReservationsCannotOverspendProjectBudget() throws Exception {
        String project = project();
        expect(
                200,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + project + "/quota",
                        Map.of("storageLimitBytes", 100, "monthlyTokenLimit", 100),
                        true,
                        false));
        String root = "/internal/v1/projects/" + project + "/quota-reservations";
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<Integer>>();
            for (int index = 0; index < 2; index++) {
                String key = "parallel-" + index;
                futures.add(
                        executor.submit(
                                () -> {
                                    ready.countDown();
                                    assertTrue(start.await(10, TimeUnit.SECONDS));

                                    return send(
                                                    admin,
                                                    "POST",
                                                    root,
                                                    Map.of(
                                                            "requestKey",
                                                            key,
                                                            "storageBytes",
                                                            0,
                                                            "tokens",
                                                            60,
                                                            "permission",
                                                            "EVAL_WRITE"),
                                                    true,
                                                    true)
                                            .statusCode();
                                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            var statuses = new ArrayList<Integer>();
            for (var future : futures) {
                statuses.add(future.get(15, TimeUnit.SECONDS));
            }
            Collections.sort(statuses);
            assertEquals(List.of(200, 429), statuses);
        }
        var usage =
                expect(
                        200,
                        send(
                                admin,
                                "GET",
                                "/api/v1/projects/" + project + "/quota",
                                null,
                                false,
                                false));
        assertEquals(60, usage.get("monthlyTokensReserved").asLong());
    }

    /**
     * 审计在数据库层不可改写，且 JDBC 会话确实持久化。
     *
     * @throws Exception JDBC 或 HTTP 调用失败。
     */
    @Test
    void auditIsAppendOnlyAndSessionsArePersisted() throws Exception {
        String project = project();

        try (var connection = connection();
                var statement = connection.createStatement()) {
            try (var rows =
                    statement.executeQuery(
                            "SELECT count(*) FROM spring_session WHERE principal_name IS NOT"
                                    + " NULL")) {
                assertTrue(rows.next());
                assertTrue(rows.getLong(1) > 0);
            }
            var exception =
                    assertThrows(
                            SQLException.class,
                            () ->
                                    statement.executeUpdate(
                                            "DELETE FROM project_audit_events WHERE project_id='"
                                                    + project
                                                    + "'"));
            assertEquals("23514", exception.getSQLState());
        }
        var events =
                expect(
                        200,
                        send(
                                admin,
                                "GET",
                                "/api/v1/projects/" + project + "/audit-events",
                                null,
                                false,
                                false));
        assertEquals(1, events.get("total").asInt());
    }

    /**
     * 重复错误登录会触发数据库原子限流，不以不存在账号绕过认证成本限制。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void loginAttemptsAreRateLimitedAcrossRequests() throws Exception {
        var client = browser();
        expect(401, send(client, "GET", "/api/v1/auth/me", null, false, false));
        String unknown = "unknown-" + UUID.randomUUID();
        var body = Map.of("username", unknown, "password", "invalid-password");
        for (int attempt = 0; attempt < 20; attempt++) {
            expect(401, send(client, "POST", "/api/v1/auth/login", body, true, false));
        }
        var response = expect(429, send(client, "POST", "/api/v1/auth/login", body, true, false));
        assertEquals("RATE_LIMITED", response.get("code").asText());
    }

    /**
     * 实际 SpringDoc 公开已实现项目接口，内部服务授权接口保持隐藏。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void publicOpenApiContainsGovernanceButHidesInternalAuthorization() throws Exception {
        var spec = expect(200, send(admin, "GET", "/v3/api-docs", null, false, false));
        assertTrue(spec.get("paths").has("/api/v1/projects/{projectId}/quota"));
        assertTrue(spec.get("paths").has("/api/v1/projects/{projectId}/members/{subjectId}"));
        spec.get("paths")
                .fieldNames()
                .forEachRemaining(path -> assertFalse(path.startsWith("/internal/")));
    }

    /**
     * 创建仅当前管理员有权访问的独立项目。
     *
     * @return 项目标识。
     * @throws Exception HTTP 失败。
     */
    private String project() throws Exception {
        return expect(
                        200,
                        send(
                                admin,
                                "POST",
                                "/api/v1/projects",
                                Map.of("name", "项目-" + UUID.randomUUID(), "description", "真实集成验证"),
                                true,
                                false))
                .get("id")
                .asText();
    }

    /**
     * 创建能够自行建项目的真实普通账号。
     *
     * @return 登录名。
     * @throws Exception HTTP 失败。
     */
    private String newUser() throws Exception {
        String name = "user-" + UUID.randomUUID().toString().substring(0, 12);
        var result =
                expect(
                        200,
                        send(
                                admin,
                                "POST",
                                "/api/v1/users",
                                Map.of(
                                        "username",
                                        name,
                                        "name",
                                        "成员",
                                        "email",
                                        name + "@example.test",
                                        "password",
                                        PASSWORD,
                                        "projectCreator",
                                        true),
                                true,
                                false));
        assertFalse(result.toString().contains("password"));

        return name;
    }

    /**
     * 使用独立 Cookie 容器创建 HTTP 客户端。
     *
     * @return 浏览器会话。
     */
    private HttpClient browser() {
        return HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /**
     * 先初始化匿名 CSRF，再完成真实密码登录。
     *
     * @param client 浏览器会话。
     * @param username 账号名。
     * @throws Exception HTTP 失败。
     */
    private void login(HttpClient client, String username) throws Exception {
        expect(401, send(client, "GET", "/api/v1/auth/me", null, false, false));
        expect(
                200,
                send(
                        client,
                        "POST",
                        "/api/v1/auth/login",
                        Map.of("username", username, "password", PASSWORD),
                        true,
                        false));
    }

    /**
     * 发送带可选 CSRF 与受信服务身份的真实 HTTP 请求。
     *
     * @param client 浏览器会话。
     * @param method HTTP 方法。
     * @param path 完整 API 路径。
     * @param body JSON 请求体，空时不发送正文。
     * @param withCsrf 是否发送会话中的真实 CSRF。
     * @param internal 是否提供测试服务密钥与调用方标识。
     * @return 真实响应。
     * @throws Exception 请求失败。
     */
    private HttpResponse<String> send(
            HttpClient client,
            String method,
            String path,
            Object body,
            boolean withCsrf,
            boolean internal)
            throws Exception {
        return send(client, method, path, body, withCsrf, internal ? "hub-eval-engine" : null);
    }

    /**
     * 发出指定已配置服务身份的请求，验证不同服务的权限边界。
     *
     * @param client 浏览器会话。
     * @param method HTTP 方法。
     * @param path 完整 API 路径。
     * @param body JSON 请求体。
     * @param withCsrf 是否发送会话 CSRF。
     * @param service 调用方标识，公开请求为空。
     * @return 真实响应。
     * @throws Exception 请求失败。
     */
    private HttpResponse<String> send(
            HttpClient client, String method, String path, Object body, boolean withCsrf, String service)
            throws Exception {
        var request =
                HttpRequest.newBuilder(uri(path))
                        .timeout(Duration.ofSeconds(15))
                        .header("Accept", "application/json");

        if (withCsrf) {
            request.header("X-XSRF-TOKEN", csrf(client));
        }
        if (service != null) {
            request.header("X-Hub-Service", service);
            request.header("X-Hub-Service-Token", "hub-pipeline".equals(service) ? PIPELINE_SERVICE_TOKEN : SERVICE_TOKEN);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));

        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 验证真实状态码并恢复 JSON，不把响应体中的失败当成成功。
     *
     * @param status 预期状态码。
     * @param response 实际响应。
     * @return JSON 载体，空响应为空节点。
     * @throws Exception JSON 不合法。
     */
    private JsonNode expect(int status, HttpResponse<String> response) throws Exception {
        assertEquals(status, response.statusCode(), response.body());
        return response.body().isBlank() ? JSON.nullNode() : JSON.readTree(response.body());
    }

    /**
     * 当前随机端口的绝对地址。
     *
     * @param path 请求路径。
     * @return 地址。
     */
    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    /**
     * 读取同源 Cookie 中的 CSRF。
     *
     * @param client 浏览器会话。
     * @return 当前令牌。
     */
    private String csrf(HttpClient client) {
        return ((CookieManager) client.cookieHandler().orElseThrow())
                .getCookieStore().getCookies().stream()
                        .filter(context -> context.getName().equals("XSRF-TOKEN"))
                        .findFirst()
                        .orElseThrow()
                        .getValue();
    }

    /**
     * 导出当前会话 Cookie 用于旧会话重放场景。
     *
     * @param client 浏览器会话。
     * @return Cookie 请求头。
     */
    private String cookies(HttpClient client) {
        return ((CookieManager) client.cookieHandler().orElseThrow())
                .getCookieStore().getCookies().stream()
                        .map(context -> context.getName() + "=" + context.getValue())
                        .reduce((firstValue, builder) -> firstValue + "; " + builder)
                        .orElse("");
    }

    /**
     * 打开只面向本次随机 Schema 的连接。
     *
     * @return 测试连接。
     * @throws SQLException 数据库不可用。
     */
    private Connection connection() throws SQLException {
        var connection =
                DriverManager.getConnection(
                        System.getenv("HUB_IT_PG_URL"),
                        System.getenv("HUB_IT_PG_USERNAME"),
                        System.getenv("HUB_IT_PG_PASSWORD"));
        connection.setSchema(SCHEMA);

        return connection;
    }

    /**
     * 删除本次创建的随机 Schema，框架随后关闭测试上下文和会话任务。
     *
     * @throws SQLException 清理失败。
     */
    @AfterAll
    void cleanup() throws SQLException {
        assertTrue(SCHEMA.matches("it_f2_http_[a-f0-9]{32}"));

        try (var connection =
                        DriverManager.getConnection(
                                System.getenv("HUB_IT_PG_URL"),
                                System.getenv("HUB_IT_PG_USERNAME"),
                                System.getenv("HUB_IT_PG_PASSWORD"));
                var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA \"" + SCHEMA + "\" CASCADE");
        }
    }

    /**
     * 测试边界的受信算子声明，不进入生产目录。
     *
     * @param name 用于漂移测试的名称。
     * @return 版本化测试契约。
     */
    private PluginDescriptor descriptor(String name) {
        return new PluginDescriptor(
                "test.fixture",
                "1",
                name,
                "仅用于测试",
                PluginKind.OPERATOR,
                PluginCapability.ROW,
                Map.of(
                        "type",
                        "object",
                        "properties",
                        Map.of("limit", Map.of("type", "integer", "minimum", 1)),
                        "required",
                        List.of("limit"),
                        "additionalProperties",
                        false));
    }

    /**
     * 冻结真实登记快照，拒绝重复、漂移、停用和跨项目引用。
     *
     * @throws Exception HTTP 或 JDBC 失败。
     */
    @Test
    void pluginSnapshotsValidateSchemaRuntimeAndIsolation() throws Exception {
        String properties = project();
        String base = "/api/v1/projects/" + properties;
        var catalog =
                expect(200, send(admin, "GET", base + "/plugin-catalog", null, false, false))
                        .get(0);
        var body =
                Map.of(
                        "executionService",
                        "PIPELINE",
                        "kind",
                        "OPERATOR",
                        "pluginId",
                        "test.fixture",
                        "version",
                        "1",
                        "fingerprint",
                        catalog.get("fingerprint").asText());
        expect(403, send(admin, "POST", base + "/plugins", body, false, false));
        var plugin = expect(200, send(admin, "POST", base + "/plugins", body, true, false));
        String id = plugin.get("id").asText();
        expect(409, send(admin, "POST", base + "/plugins", body, true, false));
        assertTrue(
                expect(
                                200,
                                send(
                                        admin,
                                        "POST",
                                        base + "/plugins/" + id + "/validate",
                                        Map.of("parameters", Map.of("limit", 2)),
                                        true,
                                        false))
                        .get("valid")
                        .asBoolean());
        var invalid =
                expect(
                        200,
                        send(
                                admin,
                                "POST",
                                base + "/plugins/" + id + "/validate",
                                Map.of("parameters", Map.of("limit", "private-test-value")),
                                true,
                                false));
        assertFalse(invalid.get("valid").asBoolean());
        assertFalse(invalid.toString().contains("private-test-value"));
        expect(
                200,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/plugins/" + id + "/reference",
                        null,
                        false,
                        true));
        expect(
                403,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/plugins/" + id + "/reference",
                        null,
                        false,
                        false));
        String other = project();
        expect(
                404,
                send(
                        admin,
                        "POST",
                        "/api/v1/projects/" + other + "/plugins/" + id + "/validate",
                        Map.of("parameters", Map.of()),
                        true,
                        false));
        when(pipeline.plugins(PIPELINE_SERVICE_TOKEN)).thenReturn(List.of(descriptor("Changed")));
        expect(
                409,
                send(
                        admin,
                        "POST",
                        base + "/plugins/" + id + "/validate",
                        Map.of("parameters", Map.of("limit", 2)),
                        true,
                        false));
        when(pipeline.plugins(PIPELINE_SERVICE_TOKEN)).thenReturn(List.of(descriptor("Fixture")));
        var disabled =
                expect(
                        200,
                        send(
                                admin,
                                "PUT",
                                base + "/plugins/" + id + "/status",
                                Map.of("status", "DISABLED", "expectedRevision", 1),
                                true,
                                false));
        assertEquals(2, disabled.get("revision").asInt());
        expect(
                409,
                send(
                        admin,
                        "POST",
                        base + "/plugins/" + id + "/validate",
                        Map.of("parameters", Map.of()),
                        true,
                        false));
        expect(
                409,
                send(
                        admin,
                        "PUT",
                        base + "/plugins/" + id + "/status",
                        Map.of("status", "ACTIVE", "expectedRevision", 1),
                        true,
                        false));
        when(pipeline.plugins(PIPELINE_SERVICE_TOKEN))
                .thenThrow(new IllegalStateException("downstream unavailable"));
        expect(503, send(admin, "GET", base + "/plugin-catalog", null, false, false));

        // 数据库独立阻止原地修改快照，即使绕过业务层也不能篡改契约。
        try (var connection = connection();
                var statement = connection.createStatement()) {
            assertThrows(
                    SQLException.class,
                    () ->
                            statement.executeUpdate(
                                    "UPDATE project_plugins SET name='changed' WHERE project_id='"
                                            + properties
                                            + "'"));
        }
    }

    /**
     * 真实密文持久化、固定掩码、轮换、认证失败及跨项目隔离。
     *
     * @throws Exception HTTP 或 JDBC 失败。
     */
    @Test
    void credentialsNeverExposeSecretsAndRotateAuthenticatedCiphertext() throws Exception {
        String properties = project();
        String base = "/api/v1/projects/" + properties + "/credentials";
        var body =
                Map.of(
                        "name",
                        "test-key",
                        "description",
                        "",
                        "kind",
                        "API_KEY",
                        "secret",
                        "only-test-secret-value");
        var created = expect(200, send(admin, "POST", base, body, true, false));
        String id = created.get("id").asText();
        assertFalse(created.has("secret"));
        assertEquals("********", created.get("mask").asText());
        assertFalse(created.toString().contains("only-test-secret-value"));
        var page = expect(200, send(admin, "GET", base, null, false, false));
        assertEquals(1, page.get("total").asInt());
        assertFalse(page.toString().contains("ciphertext"));
        assertFalse(page.toString().contains("only-test-secret-value"));
        expect(400, send(admin, "GET", base + "?page=0", null, false, false));
        expect(409, send(admin, "PUT", base + "/" + id, new HashMap<>(body), true, false));
        expect(
                403,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        false));
        expect(
                200,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        true));
        String other = project();
        expect(
                404,
                send(
                        admin,
                        "PUT",
                        "/api/v1/projects/" + other + "/credentials/" + id + "/status",
                        Map.of("status", "DISABLED", "expectedRevision", 1),
                        true,
                        false));
        byte[] original;

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                "SELECT key_id,ciphertext FROM project_credentials WHERE id=?")) {
            statement.setString(1, id);

            try (var rs = statement.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("v1", rs.getString(1));
                original = rs.getBytes(2);
                assertFalse(
                        new String(original, StandardCharsets.UTF_8)
                                .contains("only-test-secret-value"));
            }
        }
        vault.setActiveKeyId("v2");
        var wrapped =
                expect(
                        200,
                        send(
                                admin,
                                "POST",
                                base + "/" + id + "/rewrap",
                                Map.of("expectedRevision", 1),
                                true,
                                false));
        assertEquals(id, wrapped.get("id").asText());
        assertEquals(2, wrapped.get("revision").asInt());
        vault.getKeys().remove("v1");
        // 旧管理请求不能覆盖已经换钥的修订，失败不改变后续引用。
        expect(409, send(admin, "POST", base + "/" + id + "/rewrap",
                Map.of("expectedRevision", 1), true, false));
        expect(
                200,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        true));

        try (var connection2 = connection();
                var statement2 =
                        connection2.prepareStatement(
                                "UPDATE project_credentials SET ciphertext=? WHERE id=?")) {
            byte[] modified = original.clone();
            modified[0] ^= 1;
            statement2.setBytes(1, modified);
            statement2.setString(2, id);
            assertEquals(1, statement2.executeUpdate());
        }
        var failed =
                expect(
                        503,
                        send(
                                admin,
                                "POST",
                                base + "/" + id + "/rewrap",
                                Map.of("expectedRevision", 2),
                                true,
                                false));
        assertFalse(failed.toString().contains("only-test-secret-value"));
        var unchanged =
                expect(200, send(admin, "GET", base, null, false, false)).get("items").get(0);
        assertEquals(2, unchanged.get("revision").asInt());
        var disabled =
                expect(
                        200,
                        send(
                                admin,
                                "PUT",
                                base + "/" + id + "/status",
                                Map.of("status", "DISABLED", "expectedRevision", 2),
                                true,
                                false));
        assertEquals(3, disabled.get("revision").asInt());
        expect(
                409,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        true));

        try (var connection3 = connection();
                var statement3 =
                        connection3.prepareStatement(
                                """
                                    SELECT count(*)
                                    FROM project_audit_events
                                    WHERE project_id=?
                                    AND action LIKE 'CREDENTIAL_%'\
                                    """)) {
            statement3.setString(1, properties);

            try (var rs = statement3.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(3, rs.getLong(1));
            }
        }
    }

    /**
     * 真正并发的同修订秘密替换只有一次成功，数据库与审计保持一致。
     *
     * @throws Exception HTTP 或并发执行失败。
     */
    @Test
    void credentialReplacementIsOptimisticAndAudited() throws Exception {
        String properties = project();
        String base = "/api/v1/projects/" + properties + "/credentials";
        var created =
                expect(
                        200,
                        send(
                                admin,
                                "POST",
                                base,
                                Map.of(
                                        "name",
                                        "concurrent",
                                        "description",
                                        "",
                                        "kind",
                                        "SECRET",
                                        "secret",
                                        "test-initial"),
                                true,
                                false));
        String id = created.get("id").asText();
        var replacement =
                Map.of(
                        "name",
                        "concurrent",
                        "description",
                        "new",
                        "kind",
                        "SECRET",
                        "secret",
                        "test-replaced",
                        "expectedRevision",
                        1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var response =
                    executor.submit(
                            () -> send(admin, "PUT", base + "/" + id, replacement, true, false));
            var response2 =
                    executor.submit(
                            () -> send(admin, "PUT", base + "/" + id, replacement, true, false));
            var statuses =
                    List.of(response.get().statusCode(), response2.get().statusCode()).stream()
                            .sorted()
                            .toList();
            assertEquals(List.of(200, 409), statuses);
        }
        var after = expect(200, send(admin, "GET", base, null, false, false)).get("items").get(0);
        assertEquals(2, after.get("revision").asInt());
        var reference = expect(
                200,
                send(
                        admin,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        true));
        assertEquals(2, reference.required("revision").asInt());
        assertEquals("********", reference.required("mask").asText());
        assertFalse(reference.toString().contains("test-replaced"));
        assertFalse(reference.toString().contains("test-initial"));

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                """
                                    SELECT count(*)
                                    FROM project_audit_events
                                    WHERE project_id=?
                                    AND action='CREDENTIAL_REPLACED'\
                                    """)) {
            statement.setString(1, properties);

            try (var rs = statement.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(1, rs.getLong(1));
            }
        }
    }

    /**
     * 已登录成员角色立即决定凭证管理、读取与使用权。
     *
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void credentialPermissionsApplyToRealSessions() throws Exception {
        String properties = project();
        String base = "/api/v1/projects/" + properties;
        String name = newUser();
        var member = browser();
        login(member, name);
        var body =
                Map.of(
                        "name",
                        "permission-key",
                        "description",
                        "",
                        "kind",
                        "SECRET",
                        "secret",
                        "test-only");
        expect(403, send(member, "GET", base + "/credentials", null, false, false));
        String subject =
                expect(
                                200,
                                send(
                                        admin,
                                        "POST",
                                        base + "/members",
                                        Map.of(
                                                "email",
                                                name + "@example.test",
                                                "role",
                                                "DEVELOPER"),
                                        true,
                                        false))
                        .get("id")
                        .asText();
        var created = expect(200, send(admin, "POST", base + "/credentials", body, true, false));
        String id = created.get("id").asText();
        expect(403, send(member, "POST", base + "/credentials", body, true, false));
        expect(
                200,
                send(
                        member,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        true));
        expect(
                200,
                send(
                        admin,
                        "PUT",
                        base + "/members/" + subject,
                        Map.of("role", "VIEWER"),
                        true,
                        false));
        expect(200, send(member, "GET", base + "/credentials", null, false, false));
        expect(
                403,
                send(
                        member,
                        "GET",
                        "/internal/v1/projects/" + properties + "/credentials/" + id + "/reference",
                        null,
                        false,
                        true));
        vault.setEnabled(false);
        assertFalse(
                expect(200, send(admin, "GET", base + "/credentials/status", null, false, false))
                        .get("available")
                        .asBoolean());
        expect(
                503,
                send(
                        admin,
                        "POST",
                        base + "/credentials",
                        Map.of(
                                "name",
                                "other",
                                "description",
                                "",
                                "kind",
                                "SECRET",
                                "secret",
                                "test-only"),
                        true,
                        false));
    }

    /**
     * 真实 HTTP 提交幂等、内容冲突及超限回滚，取消后预算释放。
     *
     * @throws Exception HTTP 或数据库失败。
     */
    @Test
    void durableTaskSubmissionIsIdempotentAndBudgeted() throws Exception {
        var project = project();
        var root = "/api/v1/projects/" + project;
        expect(
                200,
                send(
                        admin,
                        "PUT",
                        root + "/quota",
                        Map.of("storageLimitBytes", 100, "monthlyTokenLimit", 100),
                        true,
                        false));
        var body =
                Map.of(
                        "type",
                        "EVALUATION",
                        "name",
                        "真实队列提交",
                        "payload",
                        Map.of("suiteId", "suite"),
                        "storageBytes",
                        10,
                        "tokens",
                        20);
        var first = expect(200, submitTask(project, "stable-task-key", body));
        assertEquals("QUEUED", first.get("status").asText());
        assertEquals(
                first.get("id"),
                expect(200, submitTask(project, "stable-task-key", body)).get("id"));
        var changed = new HashMap<String, Object>(body);
        changed.put("tokens", 21);
        expect(409, submitTask(project, "stable-task-key", changed));
        changed.put("storageBytes", 91);
        expect(429, submitTask(project, "over-budget", changed));
        var usage = expect(200, send(admin, "GET", root + "/quota", null, false, false));
        assertEquals(10, usage.get("storageReservedBytes").asLong());
        assertEquals(20, usage.get("monthlyTokensReserved").asLong());
        assertFalse(first.has("leaseToken"));
        assertFalse(first.has("payload"));
        var id = first.get("id").asText();
        expect(200, send(admin, "POST", root + "/tasks/" + id + "/pause", null, true, false));
        expect(200, send(admin, "POST", root + "/tasks/" + id + "/resume", null, true, false));
        assertEquals(
                "CANCELLED",
                expect(
                                200,
                                send(
                                        admin,
                                        "POST",
                                        root + "/tasks/" + id + "/cancel",
                                        null,
                                        true,
                                        false))
                        .get("status")
                        .asText());
        expect(409, send(admin, "POST", root + "/tasks/" + id + "/resume", null, true, false));
        assertEquals(
                0,
                expect(200, send(admin, "GET", root + "/quota", null, false, false))
                        .get("storageReservedBytes")
                        .asLong());
    }

    /**
     * 门禁优先领取、断点重领和旧租约隔离均在真实数据库中验证。
     *
     * @throws Exception HTTP 或数据库失败。
     */
    @Test
    void taskPriorityAndExpiredLeasePreserveCheckpointAndRejectOldWorker() throws Exception {
        var project = project();
        var low =
                expect(
                                200,
                                submitTask(
                                        project,
                                        "low",
                                        Map.of(
                                                "type",
                                                "EVALUATION",
                                                "name",
                                                "普通评测",
                                                "payload",
                                                Map.of(),
                                                "storageBytes",
                                                10,
                                                "tokens",
                                                20)))
                        .get("id")
                        .asText();
        var high =
                expect(
                                200,
                                submitTask(
                                        project,
                                        "high",
                                        Map.of(
                                                "type",
                                                "GATE_EVALUATION",
                                                "name",
                                                "门禁评测",
                                                "payload",
                                                Map.of(),
                                                "storageBytes",
                                                10,
                                                "tokens",
                                                20)))
                        .get("id")
                        .asText();
        var request =
                Map.of("workerId", "worker-1", "types", List.of("EVALUATION", "GATE_EVALUATION"));
        assertEquals(2L, taskMapper.operations(project).getQueued());
        assertEquals(2L, taskMapper.runningCount(project), "两个新入队任务均应计入在途统计");
        expect(403, send(admin, "POST", "/internal/v1/tasks/claim", request, false, false));
        var forbidden = expect(403, send(admin, "POST", "/internal/v1/tasks/claim", request, false, "hub-pipeline"));
        assertTrue(!forbidden.has("payload") && !forbidden.has("leaseToken"));
        expect(403, send(admin, "POST", "/internal/v1/tasks/claim",
                Map.of("workerId", "worker-1", "types", List.of("PIPELINE")), false, "hub-eval-engine"));
        var lease =
                expect(200, send(admin, "POST", "/internal/v1/tasks/claim", request, false, true));
        assertEquals(high, lease.path("task").path("id").asText());
        var observations = "/internal/v1/projects/" + project + "/tasks/" + high + "/observations";
        var update =
                new HashMap<String, Object>(
                        Map.of(
                                "leaseToken",
                                lease.get("leaseToken").asText(),
                                "status",
                                "RUNNING",
                                "progress",
                                20,
                                "checkpoint",
                                Map.of("node", "first"),
                                "storageBytes",
                                2,
                                "tokens",
                                3,
                                "cost",
                                0.1));
        expect(403, send(admin, "POST", observations, update, false, "hub-pipeline"));
        expect(200, send(admin, "POST", observations, update, false, true));

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                "UPDATE async_tasks SET lease_until=now()-interval '1 second' WHERE task_id=?")) {
            statement.setString(1, high);
            assertEquals(1, statement.executeUpdate());
        }
        String monitor = "/api/v1/projects/" + project + "/operations";
        var expired = expect(200, send(admin, "GET", monitor, null, false, false));
        assertEquals(1L, expired.required("tasks").required("expiredLeases").asLong());
        assertTrue(expired.required("alerts").toString().contains("EXPIRED_LEASE"));
        var recovered =
                expect(200, send(admin, "POST", "/internal/v1/tasks/claim", request, false, true));
        assertEquals(0L, taskMapper.operations(project).getExpiredLeases());
        assertEquals(high, recovered.path("task").path("id").asText());
        assertEquals("first", recovered.path("task").path("checkpoint").path("node").asText());
        assertEquals(2, recovered.path("attempt").asInt());
        expect(409, send(admin, "POST", observations, update, false, true));
        update.put("leaseToken", recovered.get("leaseToken").asText());
        update.put("status", "SUCCEEDED");
        update.put("progress", 100);
        expect(200, send(admin, "POST", observations, update, false, true));
        expect(200, send(admin, "POST", observations, update, false, true));
        update.put("checkpoint", Map.of("node", "changed"));
        expect(409, send(admin, "POST", observations, update, false, true));
        var root = "/api/v1/projects/" + project;
        expect(200, send(admin, "POST", root + "/tasks/" + low + "/cancel", null, true, false));
        var usage = expect(200, send(admin, "GET", root + "/quota", null, false, false));
        assertEquals(2, usage.path("storageUsedBytes").asLong());
        assertEquals(3, usage.path("monthlyTokensUsed").asLong());
        var completed = taskMapper.operations(project);
        assertEquals(1L, completed.getFinished());
        assertEquals(0L, completed.getQueued());
        assertEquals(0L, completed.getFailed());
        assertTrue(completed.getP95DurationSeconds() >= 0);
        assertEquals(0, usage.path("storageReservedBytes").asLong());
    }

    /**
     * 项目被另一个数据库事务锁定时，抢单必须跳过该项目并立即返回下一项目。
     *
     * @throws Exception HTTP 或数据库操作失败。
     */
    @Test
    void claimSkipsProjectLockedByConcurrentTransaction() throws Exception {
        var lockedProject = project();
        var availableProject = project();
        var body =
                Map.of(
                        "type",
                        "GATE_EVALUATION",
                        "name",
                        "竞争锁验收",
                        "payload",
                        Map.of(),
                        "storageBytes",
                        1,
                        "tokens",
                        1);
        var lockedTask = expect(200, submitTask(lockedProject, "locked", body)).get("id").asText();
        var availableTask =
                expect(200, submitTask(availableProject, "available", body)).get("id").asText();

        try (var lock = connection()) {
            lock.setAutoCommit(false);

            try (var statement =
                    lock.prepareStatement(
                            "SELECT project_id FROM projects WHERE project_id=? FOR UPDATE")) {
                statement.setString(1, lockedProject);

                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                }
            }
            var candidate =
                    assertTimeoutPreemptively(
                            Duration.ofSeconds(5),
                            () ->
                                    new TransactionTemplate(transactionManager)
                                            .execute(
                                                    status ->
                                                            taskMapper
                                                                    .candidate(
                                                                            List.of(
                                                                                    TaskType
                                                                                            .GATE_EVALUATION))
                                                                    .orElseThrow()));
            assertEquals(availableProject, candidate.getProjectId());
            assertEquals(availableTask, candidate.getId());
            lock.rollback();
        }
        expect(
                200,
                send(
                        admin,
                        "POST",
                        "/api/v1/projects/" + lockedProject + "/tasks/" + lockedTask + "/cancel",
                        null,
                        true,
                        false));
        expect(
                200,
                send(
                        admin,
                        "POST",
                        "/api/v1/projects/"
                                + availableProject
                                + "/tasks/"
                                + availableTask
                                + "/cancel",
                        null,
                        true,
                        false));
    }

    /**
     * 并发取消只留下一个请求审计，Worker 确认后结算一次且不能超报预算。
     *
     * @throws Exception HTTP 或并发执行失败。
     */
    @Test
    void runningCancellationAndFinalSettlementAreIdempotent() throws Exception {
        var project = project();
        var id =
                expect(
                                200,
                                submitTask(
                                        project,
                                        "cancel-running",
                                        Map.of(
                                                "type",
                                                "EVALUATION",
                                                "name",
                                                "取消测试",
                                                "payload",
                                                Map.of(),
                                                "storageBytes",
                                                10,
                                                "tokens",
                                                20)))
                        .get("id")
                        .asText();
        var lease =
                expect(
                        200,
                        send(
                                admin,
                                "POST",
                                "/internal/v1/tasks/claim",
                                Map.of(
                                        "workerId",
                                        "evaluation-test",
                                        "types",
                                        List.of("EVALUATION")),
                                false,
                                true));
        var path = "/api/v1/projects/" + project + "/tasks/" + id + "/cancel";

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> send(admin, "POST", path, null, true, false));
            var second = executor.submit(() -> send(admin, "POST", path, null, true, false));
            assertTrue(expect(200, first.get()).path("cancelRequested").asBoolean());
            assertTrue(expect(200, second.get()).path("cancelRequested").asBoolean());
        }
        var endpoint = "/internal/v1/projects/" + project + "/tasks/" + id + "/observations";
        var update =
                new HashMap<String, Object>(
                        Map.of(
                                "leaseToken",
                                lease.path("leaseToken").asText(),
                                "status",
                                "CANCELLED",
                                "progress",
                                10,
                                "checkpoint",
                                Map.of("node", "stopped"),
                                "storageBytes",
                                11,
                                "tokens",
                                2,
                                "cost",
                                0));
        expect(429, send(admin, "POST", endpoint, update, false, true));
        update.put("storageBytes", 1);
        expect(200, send(admin, "POST", endpoint, update, false, true));
        expect(200, send(admin, "POST", endpoint, update, false, true));
        var usage =
                expect(
                        200,
                        send(
                                admin,
                                "GET",
                                "/api/v1/projects/" + project + "/quota",
                                null,
                                false,
                                false));
        assertEquals(1, usage.path("storageUsedBytes").asLong());
        assertEquals(2, usage.path("monthlyTokensUsed").asLong());

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                """
                                    SELECT count(*)
                                    FROM project_audit_events
                                    WHERE project_id=?
                                    AND action='TASK_CANCEL_REQUESTED'\
                                    """)) {
            statement.setString(1, project);

            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    /**
     * 发送带稳定提交键的真实项目任务请求。
     *
     * @param project 项目。
     * @param key 幂等键。
     * @param body 任务请求。
     * @return 实际 HTTP 响应。
     * @throws Exception HTTP 失败。
     */
    private HttpResponse<String> submitTask(
            String project,
            String key,
            Object body)
            throws Exception {
        return admin.send(
                HttpRequest.newBuilder(uri("/api/v1/projects/" + project + "/tasks"))
                        .header("Content-Type", "application/json")
                        .header("X-XSRF-TOKEN", csrf(admin))
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** 使用生产治理组件与真实数据源，排除与本功能无关的外部中间件。 */
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({
        MybatisPlusConfiguration.class,
        GovernanceSecurityConfiguration.class,
        SessionDatabaseFailureFilter.class,
        AuthController.class,
        SdkSessionController.class,
        SdkTokenService.class,
        OverviewController.class,
        OverviewServiceImpl.class,
        ProjectController.class,
        InternalAuthorizationController.class,
        ApiExceptionHandler.class,
        AccountServiceImpl.class,
        ProjectServiceImpl.class,
        ProjectAccessService.class,
        QuotaServiceImpl.class,
        QuotaReservationAdmission.class,
        SessionCsrfService.class,
        InternalServiceGuard.class,
        LoginThrottleService.class,
        PluginController.class,
        CredentialController.class,
        InternalReferenceController.class,
        PluginServiceImpl.class,
        CredentialServiceImpl.class,
        PluginCatalogService.class,
        PluginSchemaValidator.class,
        CredentialCipher.class,
        TaskExecutionConfiguration.class,
        TaskController.class,
        InternalTaskController.class,
        TaskServiceImpl.class
    })
    static class TestApplication {}
}
