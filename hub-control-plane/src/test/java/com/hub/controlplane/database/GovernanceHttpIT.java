package com.hub.controlplane.database;

import com.fasterxml.jackson.databind.*;
import com.hub.controlplane.config.GovernanceSecurityConfiguration;
import com.hub.controlplane.controller.auth.*;
import com.hub.controlplane.controller.project.ProjectController;
import com.hub.controlplane.controller.common.ApiExceptionHandler;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.project.*;
import com.hub.controlplane.service.auth.*;
import com.hub.controlplane.service.impl.auth.AccountServiceImpl;
import com.hub.controlplane.service.impl.project.*;
import com.hub.controlplane.service.project.ProjectAccessService;
import java.net.*;
import java.net.http.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import static org.junit.jupiter.api.Assertions.*;

/** 专用 PostgreSQL 上验证真实 HTTP、持久化会话、RBAC、并发预占和追加审计，不使用内存数据库。 */
@SpringBootTest(classes=GovernanceHttpIT.TestApplication.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={
                "hub.clients.enabled=false","hub.governance.secure-cookies=false",
                "hub.governance.bootstrap-enabled=true","hub.governance.bootstrap-username=root-admin",
                "hub.governance.bootstrap-name=测试管理员","hub.governance.bootstrap-email=admin@example.test",
                "hub.governance.bootstrap-password=Only-for-integration-tests-2026",
                "management.endpoint.health.group.readiness.include=readinessState,db",
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,"+
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"+
                        "org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration,"+
                        "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"
        })
@ActiveProfiles("middleware")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GovernanceHttpIT {
    /** 每次运行独立且可校验的临时 Schema。 */
    private static final String SCHEMA="it_f2_http_"+UUID.randomUUID().toString().replace("-","");
    /** 测试专用服务密钥，不是部署凭证。 */
    private static final String SERVICE_TOKEN="test-service-token-"+UUID.randomUUID();
    /** 测试专用初始密码，不进入响应。 */
    private static final String PASSWORD="Only-for-integration-tests-2026";
    /** JSON 映射器。 */
    private static final ObjectMapper JSON=new ObjectMapper();
    /** 当前测试服务随机端口。 */
    @LocalServerPort private int port;
    /** 每个测试独立的管理员浏览器会话。 */
    private HttpClient admin;

    /**
     * 只在显式配置的专用测试数据库创建随机 Schema。
     * @param registry 动态测试配置。
     * @throws SQLException 测试数据库不可用。
     */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws SQLException {
        String url=Objects.requireNonNull(System.getenv("HUB_IT_PG_URL"),"database-it requires dedicated HUB_IT_PG_URL");
        String user=Objects.requireNonNull(System.getenv("HUB_IT_PG_USERNAME"),"database-it requires HUB_IT_PG_USERNAME");
        String password=Objects.requireNonNull(System.getenv("HUB_IT_PG_PASSWORD"),"database-it requires HUB_IT_PG_PASSWORD");
        try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.createStatement()) {
            statement.execute("CREATE SCHEMA \""+SCHEMA+"\"");
        }
        registry.add("spring.datasource.url",() -> url+(url.contains("?")?"&":"?")+"currentSchema="+SCHEMA);
        registry.add("spring.datasource.username",() -> user);
        registry.add("spring.datasource.password",() -> password);
        registry.add("spring.flyway.default-schema",() -> SCHEMA);
        registry.add("spring.flyway.schemas",() -> SCHEMA);
        registry.add("hub.governance.internal-token",() -> SERVICE_TOKEN);
    }

    /**
     * 每个场景均通过真实登录接口取得会话，不注入模拟身份。
     * @throws Exception HTTP 调用失败。
     */
    @BeforeEach
    void loginAdministrator() throws Exception {
        admin=browser();
        login(admin,"root-admin");
    }

    /**
     * 真实 Cookie 会话防固定、CSRF 轮换、退出失效及伪造身份拒绝。
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void realSessionRequiresCsrfAndInvalidatesOldCookies() throws Exception {
        var anonymous=browser();
        expect(401,send(anonymous,"GET","/api/v1/auth/me",null,false,false));
        String oldCookie=cookies(anonymous);
        String oldCsrf=csrf(anonymous);
        expect(403,send(anonymous,"POST","/api/v1/auth/login",Map.of("username","root-admin","password",PASSWORD),false,false));
        expect(200,send(anonymous,"POST","/api/v1/auth/login",Map.of("username","root-admin","password",PASSWORD),true,false));
        assertNotEquals(oldCsrf,csrf(anonymous));
        assertNotEquals(oldCookie,cookies(anonymous));
        var replay=HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
                .header("Cookie",oldCookie).GET().build(),HttpResponse.BodyHandlers.ofString());
        expect(401,replay);
        var forged=HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri("/api/v1/projects"))
                .header("X-User-Id","root-admin").header("X-Roles","PROJECT_ADMIN").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        expect(401,forged);
        expect(204,send(anonymous,"POST","/api/v1/auth/logout",null,true,false));
        expect(401,send(anonymous,"GET","/api/v1/auth/me",null,false,false));
    }

    /**
     * 组织管理员无项目越权特权，角色修改立即影响已有会话。
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void projectsAreIsolatedAndRolesApplyToExistingSessions() throws Exception {
        String project=project();
        String name=newUser();
        var member=browser();
        login(member,name);
        var other=expect(200,send(member,"POST","/api/v1/projects",Map.of("name","另一个项目","description",""),true,false)).get("id").asText();
        expect(403,send(admin,"GET","/api/v1/projects/"+other,null,false,false));
        expect(403,send(member,"GET","/api/v1/projects/"+project,null,false,false));
        var added=expect(200,send(admin,"POST","/api/v1/projects/"+project+"/members",
                Map.of("email",name+"@example.test","role","DEVELOPER"),true,false));
        String id=added.get("id").asText();
        expect(200,send(member,"GET","/api/v1/projects/"+project,null,false,false));
        expect(403,send(member,"PUT","/api/v1/projects/"+project,Map.of("name","越权","description",""),true,false));
        expect(403,send(member,"POST","/api/v1/users",Map.of("username","forged","name","伪造","email","x@example.test",
                "password",PASSWORD,"projectCreator",true),true,false));
        expect(200,send(admin,"PUT","/api/v1/projects/"+project+"/members/"+id,Map.of("role","VIEWER"),true,false));
        var view=expect(200,send(member,"GET","/api/v1/projects/"+project,null,false,false));
        assertEquals("VIEWER",view.get("role").asText());
        assertEquals(1,view.get("permissions").size());
        expect(403,send(member,"GET","/api/v1/projects/"+project+"/audit-events",null,false,false));
        expect(400,send(admin,"GET","/api/v1/projects?page=0",null,false,false));
        expect(400,send(admin,"POST","/api/v1/projects",Map.of("name"," ","description",""),true,false));
    }

    /**
     * 最后管理员不能被删除或降级；归档保留审计并停止资源访问。
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void lastAdministratorAndArchiveHistoryAreProtected() throws Exception {
        String project=project();
        String id=expect(200,send(admin,"GET","/api/v1/auth/me",null,false,false)).get("id").asText();
        expect(409,send(admin,"DELETE","/api/v1/projects/"+project+"/members/"+id,null,true,false));
        expect(409,send(admin,"PUT","/api/v1/projects/"+project+"/members/"+id,Map.of("role","VIEWER"),true,false));
        expect(200,send(admin,"PUT","/api/v1/projects/"+project,Map.of("name","更新项目","description","说明"),true,false));
        expect(204,send(admin,"DELETE","/api/v1/projects/"+project,null,true,false));
        expect(404,send(admin,"GET","/api/v1/projects/"+project,null,false,false));
        var audits=expect(200,send(admin,"GET","/api/v1/projects/"+project+"/audit-events",null,false,false));
        assertTrue(audits.get("items").size()>=3);
        assertTrue(audits.toString().contains("PROJECT_ARCHIVED"));
    }

    /**
     * 预占要求服务凭证及原会话 CSRF，重放不重复扣减，结算只能执行一次。
     * @throws Exception HTTP 或数据库调用失败。
     */
    @Test
    void quotaReservationAndSettlementAreAuthenticatedAndIdempotent() throws Exception {
        String project=project();
        String root="/internal/v1/projects/"+project+"/quota-reservations";
        expect(200,send(admin,"PUT","/api/v1/projects/"+project+"/quota",Map.of("storageLimitBytes",100,"monthlyTokenLimit",100),true,false));
        var body=Map.of("requestKey","submit","storageBytes",10,"tokens",20,"permission","EVAL_WRITE");
        expect(403,send(admin,"POST",root,body,true,false));
        expect(403,send(admin,"POST",root,body,false,true));
        var first=expect(200,send(admin,"POST",root,body,true,true));
        String id=first.get("id").asText();
        assertEquals(id,expect(200,send(admin,"POST",root,body,true,true)).get("id").asText());
        expect(409,send(admin,"POST",root,Map.of("requestKey","submit","storageBytes",10,"tokens",21,"permission","EVAL_WRITE"),true,true));
        expect(429,send(admin,"POST",root,Map.of("requestKey","too-large","storageBytes",91,"tokens",0,"permission","EVAL_WRITE"),true,true));
        expect(409,send(admin,"DELETE","/api/v1/projects/"+project,null,true,false));
        var usage=expect(200,send(admin,"GET","/api/v1/projects/"+project+"/quota",null,false,false));
        assertEquals(10,usage.get("storageReservedBytes").asLong());
        assertEquals(20,usage.get("monthlyTokensReserved").asLong());
        expect(429,send(admin,"POST",root+"/"+id+"/settle",Map.of("storageBytes",11,"tokens",0),true,true));
        expect(200,send(admin,"POST",root+"/"+id+"/settle",Map.of("storageBytes",3,"tokens",4),true,true));
        expect(200,send(admin,"POST",root+"/"+id+"/settle",Map.of("storageBytes",3,"tokens",4),true,true));
        expect(409,send(admin,"POST",root+"/"+id+"/settle",Map.of("storageBytes",3,"tokens",5),true,true));
        var settled=expect(200,send(admin,"GET","/api/v1/projects/"+project+"/quota",null,false,false));
        assertEquals(3,settled.get("storageUsedBytes").asLong());
        assertEquals(4,settled.get("monthlyTokensUsed").asLong());
        assertEquals(0,settled.get("storageReservedBytes").asLong());
        expect(429,send(admin,"PUT","/api/v1/projects/"+project+"/quota",Map.of("storageLimitBytes",2,"monthlyTokenLimit",100),true,false));
    }

    /**
     * 两个并发请求竞争同一项目余额时只有一个能成功，验证真实行锁而非模拟顺序。
     * @throws Exception 并发请求失败。
     */
    @Test
    void concurrentReservationsCannotOverspendProjectBudget() throws Exception {
        String project=project();
        expect(200,send(admin,"PUT","/api/v1/projects/"+project+"/quota",Map.of("storageLimitBytes",100,"monthlyTokenLimit",100),true,false));
        String root="/internal/v1/projects/"+project+"/quota-reservations";
        var ready=new CountDownLatch(2);
        var start=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var futures=new ArrayList<Future<Integer>>();
            for(int index=0;index<2;index++) {
                String key="parallel-"+index;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10,TimeUnit.SECONDS));
                    return send(admin,"POST",root,Map.of("requestKey",key,"storageBytes",0,"tokens",60,"permission","EVAL_WRITE"),true,true).statusCode();
                }));
            }
            assertTrue(ready.await(10,TimeUnit.SECONDS));
            start.countDown();
            var statuses=new ArrayList<Integer>();
            for(var future:futures) statuses.add(future.get(15,TimeUnit.SECONDS));
            Collections.sort(statuses);
            assertEquals(List.of(200,429),statuses);
        }
        var usage=expect(200,send(admin,"GET","/api/v1/projects/"+project+"/quota",null,false,false));
        assertEquals(60,usage.get("monthlyTokensReserved").asLong());
    }

    /**
     * 审计在数据库层不可改写，且 JDBC 会话确实持久化。
     * @throws Exception JDBC 或 HTTP 调用失败。
     */
    @Test
    void auditIsAppendOnlyAndSessionsArePersisted() throws Exception {
        String project=project();
        try(var connection=connection();var statement=connection.createStatement()) {
            try(var rows=statement.executeQuery("SELECT count(*) FROM spring_session WHERE principal_name IS NOT NULL")) {
                assertTrue(rows.next());
                assertTrue(rows.getLong(1)>0);
            }
            var exception=assertThrows(SQLException.class,() -> statement.executeUpdate(
                    "DELETE FROM project_audit_events WHERE project_id='"+project+"'"));
            assertEquals("23514",exception.getSQLState());
        }
        var events=expect(200,send(admin,"GET","/api/v1/projects/"+project+"/audit-events",null,false,false));
        assertEquals(1,events.get("total").asInt());
    }

    /**
     * 重复错误登录会触发数据库原子限流，不以不存在账号绕过认证成本限制。
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void loginAttemptsAreRateLimitedAcrossRequests() throws Exception {
        var client=browser();
        expect(401,send(client,"GET","/api/v1/auth/me",null,false,false));
        String unknown="unknown-"+UUID.randomUUID();
        var body=Map.of("username",unknown,"password","invalid-password");
        for(int attempt=0;attempt<20;attempt++) {
            expect(401,send(client,"POST","/api/v1/auth/login",body,true,false));
        }
        var response=expect(429,send(client,"POST","/api/v1/auth/login",body,true,false));
        assertEquals("RATE_LIMITED",response.get("code").asText());
    }

    /**
     * 实际 SpringDoc 公开已实现项目接口，内部服务授权接口保持隐藏。
     * @throws Exception HTTP 调用失败。
     */
    @Test
    void publicOpenApiContainsGovernanceButHidesInternalAuthorization() throws Exception {
        var spec=expect(200,send(admin,"GET","/v3/api-docs",null,false,false));
        assertTrue(spec.get("paths").has("/api/v1/projects/{projectId}/quota"));
        assertTrue(spec.get("paths").has("/api/v1/projects/{projectId}/members/{subjectId}"));
        spec.get("paths").fieldNames().forEachRemaining(path -> assertFalse(path.startsWith("/internal/")));
    }

    /**
     * 创建仅当前管理员有权访问的独立项目。
     * @return 项目标识。
     * @throws Exception HTTP 失败。
     */
    private String project() throws Exception {
        return expect(200,send(admin,"POST","/api/v1/projects",Map.of("name","项目-"+UUID.randomUUID(),"description","真实集成验证"),true,false)).get("id").asText();
    }

    /**
     * 创建能够自行建项目的真实普通账号。
     * @return 登录名。
     * @throws Exception HTTP 失败。
     */
    private String newUser() throws Exception {
        String name="user-"+UUID.randomUUID().toString().substring(0,12);
        var result=expect(200,send(admin,"POST","/api/v1/users",Map.of("username",name,"name","成员","email",name+"@example.test",
                "password",PASSWORD,"projectCreator",true),true,false));
        assertFalse(result.toString().contains("password"));
        return name;
    }

    /**
     * 使用独立 Cookie 容器创建 HTTP 客户端。
     * @return 浏览器会话。
     */
    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    /**
     * 先初始化匿名 CSRF，再完成真实密码登录。
     * @param client 浏览器会话。
     * @param username 账号名。
     * @throws Exception HTTP 失败。
     */
    private void login(HttpClient client,String username) throws Exception {
        expect(401,send(client,"GET","/api/v1/auth/me",null,false,false));
        expect(200,send(client,"POST","/api/v1/auth/login",Map.of("username",username,"password",PASSWORD),true,false));
    }

    /**
     * 发送带可选 CSRF 与受信服务身份的真实 HTTP 请求。
     * @param client 浏览器会话。
     * @param method HTTP 方法。
     * @param path 完整 API 路径。
     * @param body JSON 请求体，空时不发送正文。
     * @param withCsrf 是否发送会话中的真实 CSRF。
     * @param internal 是否提供测试服务密钥。
     * @return 真实响应。
     * @throws Exception 请求失败。
     */
    private HttpResponse<String> send(HttpClient client,String method,String path,Object body,boolean withCsrf,boolean internal) throws Exception {
        var request=HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(15)).header("Accept","application/json");
        if(withCsrf) request.header("X-XSRF-TOKEN",csrf(client));
        if(internal) request.header("X-Hub-Service-Token",SERVICE_TOKEN);
        if(body!=null) request.header("Content-Type","application/json");
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 验证真实状态码并恢复 JSON，不把响应体中的失败当成成功。
     * @param status 预期状态码。
     * @param response 实际响应。
     * @return JSON 载体，空响应为空节点。
     * @throws Exception JSON 不合法。
     */
    private JsonNode expect(int status,HttpResponse<String> response) throws Exception {
        assertEquals(status,response.statusCode(),response.body());
        return response.body().isBlank()?JSON.nullNode():JSON.readTree(response.body());
    }

    /**
     * 当前随机端口的绝对地址。
     * @param path 请求路径。
     * @return 地址。
     */
    private URI uri(String path) {
        return URI.create("http://127.0.0.1:"+port+path);
    }

    /**
     * 读取同源 Cookie 中的 CSRF。
     * @param client 浏览器会话。
     * @return 当前令牌。
     */
    private String csrf(HttpClient client) {
        return ((CookieManager)client.cookieHandler().orElseThrow()).getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow().getValue();
    }

    /**
     * 导出当前会话 Cookie 用于旧会话重放场景。
     * @param client 浏览器会话。
     * @return Cookie 请求头。
     */
    private String cookies(HttpClient client) {
        return ((CookieManager)client.cookieHandler().orElseThrow()).getCookieStore().getCookies().stream()
                .map(c -> c.getName()+"="+c.getValue()).reduce((a,b) -> a+"; "+b).orElse("");
    }

    /**
     * 打开只面向本次随机 Schema 的连接。
     * @return 测试连接。
     * @throws SQLException 数据库不可用。
     */
    private Connection connection() throws SQLException {
        var connection=DriverManager.getConnection(System.getenv("HUB_IT_PG_URL"),System.getenv("HUB_IT_PG_USERNAME"),System.getenv("HUB_IT_PG_PASSWORD"));
        connection.setSchema(SCHEMA);
        return connection;
    }

    /**
     * 删除本次创建的随机 Schema，框架随后关闭测试上下文和会话任务。
     * @throws SQLException 清理失败。
     */
    @AfterAll
    void cleanup() throws SQLException {
        assertTrue(SCHEMA.matches("it_f2_http_[a-f0-9]{32}"));
        try(var connection=DriverManager.getConnection(System.getenv("HUB_IT_PG_URL"),System.getenv("HUB_IT_PG_USERNAME"),System.getenv("HUB_IT_PG_PASSWORD"));
            var statement=connection.createStatement()) {
            statement.execute("DROP SCHEMA \""+SCHEMA+"\" CASCADE");
        }
    }

    /** 使用生产治理组件与真实数据源，排除与本功能无关的外部中间件。 */
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({GovernanceSecurityConfiguration.class,AuthController.class,ProjectController.class,
            InternalAuthorizationController.class,ApiExceptionHandler.class,UserAccountMapper.class,ProjectMapper.class,QuotaMapper.class,
            AccountServiceImpl.class,ProjectServiceImpl.class,ProjectAccessService.class,QuotaServiceImpl.class,
            SessionCsrfService.class,InternalServiceGuard.class,LoginThrottleService.class})
    static class TestApplication {}
}
