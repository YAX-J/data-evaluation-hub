package com.hub.controlplane.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.minio.GetBucketPolicyArgs;
import io.minio.MinioClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.kafka.core.KafkaAdmin;

/** 已有中间件的真实验收；除 ClickHouse 幂等建表外，本 profile 不修改远程资源。 */
class InfrastructureMiddlewareIT {

    /**
     * 验证三个服务账号均无管理能力、PUBLIC 不可连接且没有 FDW 绕过服务边界。
     *
     * @throws SQLException 连接或目录查询失败时令验收失败。
     */
    @Test
    void postgresRolesAndDatabaseGrantsAreIsolated() throws SQLException {
        for (String service : List.of("CONTROL", "PIPELINE", "EVAL")) {
            try (var connection =
                            DriverManager.getConnection(
                                    required("HUB_" + service + "_DB_URL"),
                                    required("HUB_" + service + "_DB_USERNAME"),
                                    required("HUB_" + service + "_DB_PASSWORD"));
                    var statement = connection.createStatement()) {
                statement.setQueryTimeout(5);

                try (var rows =
                        statement.executeQuery(
                                """
                                    SELECT rolcanlogin AND NOT rolsuper AND NOT rolcreatedb
                                           AND NOT rolcreaterole AND NOT rolreplication AND NOT rolbypassrls,
                                           (SELECT count(*) FROM pg_foreign_server),
                                           (SELECT count(*) FROM pg_foreign_table),
                                           (SELECT count(*) FROM pg_database database, LATERAL
                                              aclexplode(coalesce(database.datacl, acldefault('d', database.datdba))) acl
                                            WHERE database.datname = current_database()
                                              AND acl.grantee = 0 AND acl.privilege_type = 'CONNECT')
                                    FROM pg_roles WHERE rolname = current_user
                                    \
                                    """)) {
                    assertTrue(rows.next());
                    assertTrue(rows.getBoolean(1), "业务角色必须为受限登录账号");
                    assertEquals(0, rows.getLong(2));
                    assertEquals(0, rows.getLong(3));
                    assertEquals(0, rows.getLong(4), "PUBLIC 不能连接服务数据库");
                }

                try (var rows =
                        statement.executeQuery(
                                """
                                    SELECT datname = current_database(), has_database_privilege(current_user, oid, 'CONNECT')
                                    FROM pg_database WHERE datname IN ('hub_control', 'hub_pipeline', 'hub_eval')
                                    \
                                    """)) {
                    int databases = 0;
                    while (rows.next()) {
                        assertEquals(rows.getBoolean(1), rows.getBoolean(2), "仅允许连接自己的服务数据库");
                        databases++;
                    }
                    assertEquals(3, databases);
                }
            }
        }
    }

    /** 验证真实连接拒绝跨库账号和错误密码，不依赖权限目录推断。 */
    @Test
    void postgresRejectsCrossServiceConnectionsAndWrongPassword() {
        for (String source : List.of("CONTROL", "PIPELINE", "EVAL")) {
            for (String target : List.of("CONTROL", "PIPELINE", "EVAL")) {
                if (!source.equals(target)) {
                    var failure =
                            assertThrows(
                                    SQLException.class,
                                    () ->
                                            DriverManager.getConnection(
                                                    required("HUB_" + target + "_DB_URL"),
                                                    required("HUB_" + source + "_DB_USERNAME"),
                                                    required("HUB_" + source + "_DB_PASSWORD")));
                    assertEquals("42501", failure.getSQLState());
                }
            }
            var failure =
                    assertThrows(
                            SQLException.class,
                            () ->
                                    DriverManager.getConnection(
                                            required("HUB_" + source + "_DB_URL"),
                                            required("HUB_" + source + "_DB_USERNAME"),
                                            "invalid-" + UUID.randomUUID()));
            assertEquals("28P01", failure.getSQLState());
        }
    }

    /**
     * 验证实际桶已启用版本控制且没有允许匿名访问的策略，错误密钥导致就绪检查失败。
     *
     * @throws Exception 策略读取失败时令验收失败，拒绝访问不能被当作私有证明。
     */
    @Test
    void objectStorageIsPrivateVersionedAndRejectsWrongCredentials() throws Exception {
        var properties = new ObjectStorageProperties();
        properties.setEndpoint(required("HUB_S3_ENDPOINT"));
        properties.setAccessKey(required("HUB_S3_ACCESS_KEY"));
        properties.setSecretKey(required("HUB_S3_SECRET_KEY"));
        properties.setBucket(required("HUB_S3_BUCKET"));
        assertEquals("hub-datasets", properties.getBucket());
        var configuration = new ObjectStorageConfiguration();

        try (var client = configuration.objectStorageClient(properties)) {
            assertEquals(
                    Status.UP,
                    configuration
                            .objectStorageHealthIndicator(client, properties)
                            .health()
                            .getStatus());

            var policy =
                    client.getBucketPolicy(
                            GetBucketPolicyArgs.builder().bucket(properties.getBucket()).build());

            // SDK 8.5.17 将 NoSuchBucketPolicy 转为空串；其他错误继续抛出，不能误判为私有。
            if (!policy.isEmpty()) {
                var statements = new ObjectMapper().readTree(policy).path("Statement");
                assertTrue(statements.isArray(), "策略结构必须可判定");
                for (var statement : statements) {
                    if ("Allow".equals(statement.path("Effect").asText())) {
                        // 保守拒绝任何通配主体，不能把有条件的匿名授权当作私有桶。
                        assertFalse(statement.path("Principal").toString().contains("\"*\""));
                    }
                }
            }
        }
        properties.setSecretKey("invalid-" + UUID.randomUUID());

        try (var client = configuration.objectStorageClient(properties)) {
            var health = configuration.objectStorageHealthIndicator(client, properties).health();
            assertEquals(Status.DOWN, health.getStatus());
            assertFalse(health.toString().contains(properties.getSecretKey()));
        }

        try (var client = MinioClient.builder().endpoint(properties.getEndpoint()).build()) {
            client.setTimeout(3000, 10000, 10000);
            assertEquals(
                    Status.DOWN,
                    configuration
                            .objectStorageHealthIndicator(client, properties)
                            .health()
                            .getStatus());
        }
    }

    /** 验证 DB 0 的真实 Redis PING，连接失败时不能被视作成功。 */
    @Test
    void redisDatabaseZeroRespondsToPing() {
        var redis =
                new RedisStandaloneConfiguration(
                        required("HUB_REDIS_HOST"), Integer.parseInt(required("HUB_REDIS_PORT")));
        redis.setDatabase(0);
        redis.setUsername(System.getenv("HUB_REDIS_USERNAME"));
        redis.setPassword(RedisPassword.of(System.getenv().getOrDefault("HUB_REDIS_PASSWORD", "")));
        var options = LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(3));

        if (Boolean.parseBoolean(System.getenv("HUB_REDIS_SSL"))) {
            options.useSsl();
        }

        var factory = new LettuceConnectionFactory(redis, options.build());

        try {
            factory.afterPropertiesSet();

            try (var connection = factory.getConnection()) {
                assertEquals("PONG", connection.ping());
                assertEquals(0, factory.getDatabase());
            }
        } finally {
            factory.destroy();
        }
    }

    /** 验证现有 Kafka 返回可达节点元数据，不创建主题或发送消息。 */
    @Test
    void kafkaReturnsClusterMetadata() {
        var values = new HashMap<String, Object>();
        values.put("bootstrap.servers", required("HUB_KAFKA_BOOTSTRAP_SERVERS"));
        values.put(
                "security.protocol",
                System.getenv().getOrDefault("HUB_KAFKA_SECURITY_PROTOCOL", "PLAINTEXT"));
        values.put(
                "sasl.mechanism",
                System.getenv().getOrDefault("HUB_KAFKA_SASL_MECHANISM", "PLAIN"));
        var jaas = System.getenv("HUB_KAFKA_SASL_JAAS_CONFIG");

        if (jaas != null && !jaas.isBlank()) {
            values.put("sasl.jaas.config", jaas);
        }

        var configuration = new KafkaConnectivityConfiguration();

        try (var client = configuration.kafkaConnectivityClient(new KafkaAdmin(values))) {
            assertEquals(
                    Status.UP, configuration.kafkaHealthIndicator(client).health().getStatus());
        }
    }

    /**
     * 验证四服务实际健康及就绪，仅接受 UP，响应不得暴露组件异常或连接配置。
     *
     * @throws Exception 网络或响应解析失败时令验收失败。
     */
    @Test
    void fourApplicationsAreReadyWithoutExposingDetails() throws Exception {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            for (String service : List.of("CONTROL", "PIPELINE", "EVAL", "GATEWAY")) {
                var base = required("HUB_IT_" + service + "_URL");
                for (String path : List.of("/actuator/health", "/actuator/health/readiness")) {
                    var response =
                            client.send(
                                    HttpRequest.newBuilder(URI.create(base + path))
                                            .timeout(Duration.ofSeconds(15))
                                            .GET()
                                            .build(),
                                    HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, response.statusCode(), service + " 健康状态必须成功");
                    var health = new ObjectMapper().readTree(response.body());
                    assertEquals("UP", health.path("status").asText());
                    assertFalse(health.has("components"));
                    assertFalse(health.has("details"));
                }
            }
        }
    }

    /**
     * 缺少显式验收配置时失败，不跳过测试且不输出参数值。
     *
     * @param name 环境变量名称。
     * @return 非空连接参数。
     */
    private static String required(String name) {
        var value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), () -> "缺少中间件验收参数：" + name);

        return value;
    }
}
