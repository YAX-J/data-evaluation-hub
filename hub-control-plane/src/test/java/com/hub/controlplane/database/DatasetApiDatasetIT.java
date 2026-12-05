package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.controlplane.controller.dataset.DatasetController;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.infrastructure.ObjectStorageConfiguration;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.dataset.DatasetFiles;
import com.hub.controlplane.service.dataset.DatasetFingerprint;
import com.hub.controlplane.service.dataset.DatasetImportService;
import com.hub.controlplane.service.dataset.DatasetImportTransactions;
import com.hub.controlplane.service.dataset.DatasetImportWorker;
import com.hub.controlplane.service.impl.dataset.DatasetServiceImpl;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.enums.TaskType;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.RemoveBucketArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketVersioningArgs;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 专用 PostgreSQL 与真实 MinIO 上的完整 HTTP 导入、发布、冻结及租约恢复验收。 */
@SpringBootTest(
        classes = DatasetApiDatasetIT.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "hub.clients.enabled=false",
            "hub.tasks.worker-enabled=false",
            "hub.governance.secure-cookies=false",
            "hub.governance.bootstrap-enabled=true",
            "hub.governance.bootstrap-username=dataset-test-admin",
            "hub.governance.bootstrap-name=数据集验收管理员",
            "hub.governance.bootstrap-email=dataset@example.test",
            "hub.governance.bootstrap-password=Test-only-Dataset-2026-password",
            "management.endpoint.health.group.readiness.include=readinessState,db,objectStorage",
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration,org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"
        })
@ActiveProfiles("middleware")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DatasetApiDatasetIT {

    /** 每次测试独占 Schema，不使用业务数据库表。 */
    private static final String SCHEMA = "it_d1d2_" + UUID.randomUUID().toString().replace("-", "");

    /** 每次测试独占桶，不创建或清空业务桶。 */
    private static final String BUCKET = "it-d1d2-" + UUID.randomUUID().toString().replace("-", "");

    /** 测试数据的 JSON 编码器。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 随机服务端口。 */
    @LocalServerPort
    private int port;

    /** 测试专用真实管理员会话。 */
    private HttpClient admin;

    /** 获得实际生产组件驱动受控 Worker，不替换存储或数据库实现。 */
    @Autowired
    private ApplicationContext context;

    /** 本测试不调用插件目录；下游 Feign 边界有独立集成测试。 */
    @MockitoBean
    private PipelineClient pipeline;

    /** 本场景不执行评测插件发现。 */
    @MockitoBean
    private EvaluationClient evaluation;

    /**
     * 建立随机 Schema 与私有版本测试桶；缺少显式测试配置直接失败。
     *
     * @param registry 测试属性注册。
     * @throws Exception 实际测试资源不可用。
     */
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws Exception {
        try (var connection = connection();
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + SCHEMA);
        }

        try (var minio = minio()) {
            minio.makeBucket(MakeBucketArgs.builder().bucket(BUCKET).build());
            minio.setBucketVersioning(
                    SetBucketVersioningArgs.builder()
                            .bucket(BUCKET)
                            .config(
                                    new VersioningConfiguration(
                                            VersioningConfiguration.Status.ENABLED, null))
                            .build());
        }
        registry.add(
                "spring.datasource.url",
                () ->
                        env("HUB_IT_PG_URL")
                                + (env("HUB_IT_PG_URL").contains("?") ? "&" : "?")
                                + "currentSchema="
                                + SCHEMA);
        registry.add("spring.datasource.username", () -> env("HUB_IT_PG_USERNAME"));
        registry.add("spring.datasource.password", () -> env("HUB_IT_PG_PASSWORD"));
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add(
                "hub.governance.internal-token",
                () -> "dataset-test-service-token-for-isolation-2026");
        registry.add("hub.object-storage.enabled", () -> true);
        registry.add("hub.object-storage.endpoint", () -> env("HUB_IT_S3_ENDPOINT"));
        registry.add("hub.object-storage.access-key", () -> env("HUB_IT_S3_ACCESS_KEY"));
        registry.add("hub.object-storage.secret-key", () -> env("HUB_IT_S3_SECRET_KEY"));
        registry.add("hub.object-storage.bucket", () -> BUCKET);
    }

    /**
     * 使用真实密码登录，不注入模拟用户。
     *
     * @throws Exception HTTP 失败。
     */
    @BeforeEach
    void login() throws Exception {
        admin =
                HttpClient.newBuilder()
                        .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                        .build();
        expect(401, send("GET", "/api/v1/auth/me", null));
        expect(
                200,
                send(
                        "POST",
                        "/api/v1/auth/login",
                        Map.of(
                                "username",
                                "dataset-test-admin",
                                "password",
                                "Test-only-Dataset-2026-password")));
    }

    /**
     * 验证完整 JSONL 导入、人工复核、发布冻结、父血缘、分支标签和全量 Diff。
     *
     * @throws Exception 实际网络、数据库或对象读写失败。
     */
    @Test
    void importsReviewsPublishesAndDiffsImmutableVersions() throws Exception {
        var project = project();
        var dataset = dataset(project);
        var root = "/api/v1/projects/" + project + "/datasets/" + dataset;
        byte[] source =
                "{\"id\":\"a\",\"payload\":{\"prompt\":\"one\"}}\n{\"id\":\"b\",\"payload\":{\"prompt\":\"two\"}}\n"
                        .getBytes(StandardCharsets.UTF_8);
        var queued =
                expect(
                        200,
                        upload(
                                root,
                                "stable-import",
                                "source.jsonl",
                                source,
                                Map.of("version", "v1", "split", "EVAL")));
        assertEquals(
                queued.get("id"),
                expect(
                                200,
                                upload(
                                        root,
                                        "stable-import",
                                        "renamed.jsonl",
                                        source,
                                        Map.of("version", "v1", "split", "EVAL")))
                        .get("id"));
        executeNext();
        var completed =
                expect(200, send("GET", root + "/imports/" + queued.path("id").asText(), null));
        assertEquals("SUCCEEDED", completed.path("status").asText(), completed.toString());
        var first = completed.path("outputVersionId").asText();
        var versions = expect(200, send("GET", root + "/versions", null));
        assertEquals(1, versions.path("total").asInt());
        assertEquals("PENDING", versions.path("items").get(0).path("privacyStatus").asText());
        var samples =
                expect(
                        200,
                        send(
                                "GET",
                                root + "/versions/" + first + "/samples?page=2&pageSize=1",
                                null));
        assertEquals(2, samples.path("total").asInt());
        assertEquals("b", samples.path("items").get(0).path("id").asText());
        assertEquals("two", samples.path("items").get(0).path("payload").path("prompt").asText());
        expect(409, send("POST", root + "/versions/" + first + "/publish", Map.of()));
        approve(root, first);
        var other = project();
        expect(404, send("GET", "/api/v1/projects/" + other + "/datasets/" + dataset, null));
        expect(
                404,
                send(
                        "GET",
                        "/api/v1/projects/"
                                + other
                                + "/datasets/"
                                + dataset
                                + "/imports/"
                                + queued.path("id").asText(),
                        null));
        var published =
                expect(200, send("POST", root + "/versions/" + first + "/publish", Map.of()));
        assertEquals("PUBLISHED", published.path("status").asText());
        assertEquals(64, published.path("contentHash").asText().length());

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                "UPDATE dataset_sample_index SET content_hash=repeat('b',64) WHERE version_id=?")) {
            statement.setString(1, first);
            assertEquals(
                    "23514",
                    assertThrows(SQLException.class, statement::executeUpdate).getSQLState());
        }
        expect(409, send("DELETE", root + "/versions/" + first + "/samples/a", null));
        expect(409, send("PATCH", root + "/versions/" + first, Map.of("storageUri", "changed")));
        expect(200, send("POST", root + "/refs/BRANCH", Map.of("name", "dev", "versionId", first)));
        expect(200, send("POST", root + "/refs/TAG", Map.of("name", "gold", "versionId", first)));
        byte[] next =
                "{\"id\":\"a\",\"payload\":{\"prompt\":\"changed\"}}\n{\"id\":\"c\",\"payload\":{\"prompt\":\"new\"}}\n"
                        .getBytes(StandardCharsets.UTF_8);
        var secondTask =
                expect(
                        200,
                        upload(
                                root,
                                "second",
                                "source.jsonl",
                                next,
                                Map.of(
                                        "version",
                                        "v2",
                                        "split",
                                        "EVAL",
                                        "parentVersionId",
                                        first)));
        executeNext();
        var second =
                expect(200, send("GET", root + "/imports/" + secondTask.path("id").asText(), null))
                        .path("outputVersionId")
                        .asText();
        approve(root, second);
        var secondVersion =
                expect(200, send("POST", root + "/versions/" + second + "/publish", Map.of()));
        assertEquals(first, secondVersion.path("parentVersionIds").get(0).asText());
        var diff =
                expect(
                        200,
                        send(
                                "GET",
                                root
                                        + "/versions/diff?fromVersionId="
                                        + first
                                        + "&toVersionId="
                                        + second,
                                null));
        assertEquals(1, diff.path("added").asLong());
        assertEquals(1, diff.path("removed").asLong());
        assertEquals(1, diff.path("changed").asLong());
        assertEquals(0, diff.path("unchanged").asLong());
        expect(
                200,
                send(
                        "POST",
                        root + "/refs/BRANCH",
                        Map.of("name", "dev", "versionId", second, "expectedVersionId", first)));
        expect(
                409,
                send(
                        "POST",
                        root + "/refs/BRANCH",
                        Map.of("name", "dev", "versionId", first, "expectedVersionId", first)));
        expect(409, send("POST", root + "/refs/TAG", Map.of("name", "gold", "versionId", second)));
        assertEquals(2, expect(200, send("GET", root + "/refs", null)).size());
    }

    /**
     * 开发者可管理数据但不能冒充项目管理员完成人工复核，非成员项目继续拒绝访问。
     *
     * @throws Exception 实际账号和 HTTP 调用失败。
     */
    @Test
    void enforcesDatasetAndReviewPermissions() throws Exception {
        var project = project();
        var other = project();
        var root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        var queued =
                expect(
                        200,
                        upload(
                                root,
                                "review-role",
                                "source.jsonl",
                                "{\"prompt\":\"test\"}\n".getBytes(StandardCharsets.UTF_8),
                                Map.of("version", "v1", "split", "EVAL")));
        executeNext();
        var done = expect(200, send("GET", root + "/imports/" + queued.path("id").asText(), null));
        var login = "developer-" + UUID.randomUUID();
        var email = login + "@example.test";
        expect(
                200,
                send(
                        "POST",
                        "/api/v1/users",
                        Map.of(
                                "username",
                                login,
                                "name",
                                "数据开发者",
                                "email",
                                email,
                                "password",
                                "Test-only-Dataset-Developer-2026",
                                "projectCreator",
                                false)));
        expect(
                200,
                send(
                        "POST",
                        "/api/v1/projects/" + project + "/members",
                        Map.of("email", email, "role", "DEVELOPER")));
        var original = admin;

        try {
            admin =
                    HttpClient.newBuilder()
                            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                            .build();
            expect(401, send("GET", "/api/v1/auth/me", null));
            expect(
                    200,
                    send(
                            "POST",
                            "/api/v1/auth/login",
                            Map.of(
                                    "username",
                                    login,
                                    "password",
                                    "Test-only-Dataset-Developer-2026")));
            expect(200, send("GET", root, null));
            expect(403, send("GET", "/api/v1/projects/" + other + "/datasets", null));
            expect(
                    403,
                    send(
                            "POST",
                            root + "/versions/" + done.path("outputVersionId").asText() + "/review",
                            Map.of(
                                    "privacyPassed",
                                    true,
                                    "leakagePassed",
                                    true,
                                    "reason",
                                    "开发者不能自行审批")));
        } finally {
            admin = original;
        }
    }

    /**
     * CSV 字段映射和 JSONL 精确错误行均真实处理，失败不会把草稿伪装为可发布版本。
     *
     * @throws Exception 实际读写失败。
     */
    @Test
    void mapsCsvAndReportsRealInputErrors() throws Exception {
        var project = project();
        var root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        var contract =
                JSON.writeValueAsString(
                        Map.of(
                                "name",
                                "qa",
                                "version",
                                "1",
                                "fieldMappings",
                                List.of(
                                        Map.of(
                                                "sourcePath",
                                                "/question",
                                                "targetField",
                                                "prompt",
                                                "required",
                                                true))));
        var task =
                expect(
                        200,
                        upload(
                                root,
                                "csv",
                                "input.csv",
                                "id,question\na,\"hello, world\"\n"
                                        .getBytes(StandardCharsets.UTF_8),
                                Map.of("version", "csv1", "split", "TRAIN", "contract", contract)));
        executeNext();
        var result = expect(200, send("GET", root + "/imports/" + task.path("id").asText(), null));
        assertEquals("SUCCEEDED", result.path("status").asText(), result.toString());
        var preview =
                expect(
                        200,
                        send(
                                "GET",
                                root
                                        + "/versions/"
                                        + result.path("outputVersionId").asText()
                                        + "/samples",
                                null));
        assertEquals(
                "hello, world",
                preview.path("items").get(0).path("payload").path("prompt").asText());
        assertEquals("TRAIN", preview.path("items").get(0).path("split").asText());
        var invalid =
                expect(
                        200,
                        upload(
                                root,
                                "missing",
                                "input.jsonl",
                                "{\"question\":\"ok\"}\n{\"other\":\"private-input\"}\n"
                                        .getBytes(StandardCharsets.UTF_8),
                                Map.of("version", "bad1", "split", "EVAL", "contract", contract)));
        executeNext();
        var failure =
                expect(200, send("GET", root + "/imports/" + invalid.path("id").asText(), null));
        assertEquals("FAILED", failure.path("status").asText());
        assertEquals("IMPORT_REQUIRED_FIELD:line=2", failure.path("error").asText());
        assertFalse(failure.toString().contains("private-input"));
        expect(
                422,
                upload(
                        root,
                        "zip",
                        "source.zip",
                        new byte[] {'P', 'K', 3, 4},
                        Map.of("version", "zip", "split", "EVAL")));
        expect(
                422,
                upload(
                        root,
                        "traversal",
                        "../source.jsonl",
                        "{}\n".getBytes(StandardCharsets.UTF_8),
                        Map.of("version", "path", "split", "EVAL")));
    }

    /**
     * 实际 Parquet 文件经过上传、解析和重新分片，不接受扩展名伪装。
     *
     * @throws Exception 文件或网络失败。
     */
    @Test
    void importsRealParquet() throws Exception {
        var project = project();
        var root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        var path = Files.createTempFile("it-parquet-", ".parquet");

        try {
            var converter = context.getBean(DatasetSampleConverter.class);
            var files = context.getBean(DatasetFiles.class);

            try (var writer = files.writer(path)) {
                writer.write(
                        files.record(
                                converter.convert(
                                        Map.of(
                                                "id",
                                                "p",
                                                "payload",
                                                Map.of("prompt", "actual parquet")),
                                        new DatasetImportRequest("v1", DataSplit.EVAL, null, null),
                                        Modality.TEXT,
                                        0)));
            }
            var task =
                    expect(
                            200,
                            upload(
                                    root,
                                    "parquet",
                                    "input.parquet",
                                    Files.readAllBytes(path),
                                    Map.of("version", "p1", "split", "EVAL")));
            executeNext();
            var result =
                    expect(200, send("GET", root + "/imports/" + task.path("id").asText(), null));
            assertEquals("SUCCEEDED", result.path("status").asText(), result.toString());
            var values =
                    expect(
                            200,
                            send(
                                    "GET",
                                    root
                                            + "/versions/"
                                            + result.path("outputVersionId").asText()
                                            + "/samples",
                                    null));
            assertEquals(
                    "actual parquet",
                    values.path("items").get(0).path("payload").path("prompt").asText());
        } finally {
            Files.deleteIfExists(path);
        }
    }

    /**
     * 在分片断点后更换实际租约，旧执行者不能提交后续内容，十万行在 512 MiB JVM 内完成。
     *
     * @throws Exception 并发执行、网络或数据库失败。
     */
    @Test
    void resumesOneHundredThousandRowsWithoutDuplicateSamples() throws Exception {
        var project = project();
        var dataset = dataset(project);
        var root = "/api/v1/projects/" + project + "/datasets/" + dataset;
        var text = new StringBuilder();
        for (int index = 0; index < 100000; index++) {
            text.append("{\"id\":\"sample-")
                    .append(index)
                    .append("\",\"payload\":{\"prompt\":\"row-actual-test\"}}\n");
        }
        var task =
                expect(
                        200,
                        upload(
                                root,
                                "large",
                                "large.jsonl",
                                text.toString().getBytes(StandardCharsets.UTF_8),
                                Map.of("version", "large", "split", "EVAL")));
        var service = context.getBean(TaskService.class);
        var first =
                service.claim(new TaskClaimRequest("import-old", List.of(TaskType.DATASET_IMPORT)));
        var worker = worker();

        try (var executor = Executors.newSingleThreadExecutor()) {
            var execution = executor.submit(() -> worker.execute(first));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            long committed = 0;
            while (committed == 0 && System.nanoTime() < deadline) {
                try (var connection = connection();
                        var statement =
                                connection.prepareStatement(
                                        "SELECT (checkpoint->>'rows')::bigint FROM "
                                                + SCHEMA
                                                + ".async_tasks WHERE task_id=?")) {
                    statement.setString(1, task.path("id").asText());

                    try (var rows = statement.executeQuery()) {
                        if (rows.next()) {
                            committed = rows.getLong(1);
                        }
                    }
                }
                if (committed == 0) {
                    Thread.sleep(20);
                }
            }
            assertTrue(committed > 0 && committed < 100000, "必须观察到可恢复的中间断点");

            try (var connection = connection();
                    var statement =
                            connection.prepareStatement(
                                    "UPDATE "
                                            + SCHEMA
                                            + ".async_tasks SET lease_until=now()-interval '1 second' WHERE task_id=?")) {
                statement.setString(1, task.path("id").asText());
                statement.executeUpdate();
            }
            var recovered =
                    service.claim(
                            new TaskClaimRequest(
                                    "import-recovered", List.of(TaskType.DATASET_IMPORT)));
            assertEquals(2, recovered.getAttempt());
            worker.execute(recovered);
            execution.get(60, TimeUnit.SECONDS);
        }
        var result = expect(200, send("GET", root + "/imports/" + task.path("id").asText(), null));
        assertEquals("SUCCEEDED", result.path("status").asText(), result.toString());
        var version = result.path("outputVersionId").asText();
        var page =
                expect(
                        200,
                        send(
                                "GET",
                                root + "/versions/" + version + "/samples?page=10000&pageSize=10",
                                null));
        assertEquals(100000, page.path("total").asLong());
        assertEquals(10, page.path("items").size());
        assertEquals("sample-99999", page.path("items").get(9).path("id").asText());
    }

    /**
     * 仅清理本次随机测试桶及 Schema，绝不调用业务库 clean。
     *
     * @throws Exception 专用测试资源清理失败。
     */
    @AfterAll
    void cleanup() throws Exception {
        worker().cleanSources();

        try (var minio = minio()) {
            for (var result :
                    minio.listObjects(
                            ListObjectsArgs.builder()
                                    .bucket(BUCKET)
                                    .recursive(true)
                                    .includeVersions(true)
                                    .build())) {
                var item = result.get();
                minio.removeObject(
                        RemoveObjectArgs.builder()
                                .bucket(BUCKET)
                                .object(item.objectName())
                                .versionId(item.versionId())
                                .build());
            }
            minio.removeBucket(RemoveBucketArgs.builder().bucket(BUCKET).build());
        }

        try (var connection = connection();
                var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
    }

    /** 执行当前真实导入队列中的一项。 */
    private void executeNext() {
        var lease =
                context.getBean(TaskService.class)
                        .claim(
                                new TaskClaimRequest(
                                        "dataset-test-worker", List.of(TaskType.DATASET_IMPORT)));
        assertTrue(lease != null, "必须存在真实排队任务");
        worker().execute(lease);
    }

    /**
     * 构造使用真实生产依赖的测试驱动器，不启用自动调度以便精确注入租约故障。
     *
     * @return 真实 Worker。
     */
    private DatasetImportWorker worker() {
        return new DatasetImportWorker(
                context.getBean(TaskService.class),
                context.getBean(TaskMapper.class),
                context.getBean(DatasetMapper.class),
                context.getBean(DatasetObjectStore.class),
                context.getBean(DatasetFiles.class),
                context.getBean(DatasetSampleConverter.class),
                context.getBean(DatasetImportTransactions.class),
                context.getBean(ExecutorService.class));
    }

    /**
     * 创建本测试项目。
     *
     * @return 项目标识。
     * @throws Exception HTTP 失败。
     */
    private String project() throws Exception {
        return expect(
                        200,
                        send(
                                "POST",
                                "/api/v1/projects",
                                Map.of(
                                        "name",
                                        "dataset-it-" + UUID.randomUUID(),
                                        "description",
                                        "")))
                .path("id")
                .asText();
    }

    /**
     * 创建本测试私有数据集。
     *
     * @param project 项目。
     * @return 数据集标识。
     * @throws Exception HTTP 失败。
     */
    private String dataset(String project) throws Exception {
        var result =
                expect(
                        200,
                        send(
                                "POST",
                                "/api/v1/projects/" + project + "/datasets",
                                Map.of("name", "真实样本", "description", "", "modality", "TEXT")));
        assertEquals("PRIVATE", result.path("visibility").asText());

        return result.path("id").asText();
    }

    /**
     * 对已知无敏感字段和跨区重复的测试夹具执行真实人工复核接口。
     *
     * @param root 当前资产路径。
     * @param version 实际版本。
     * @throws Exception HTTP 失败。
     */
    private void approve(String root, String version) throws Exception {
        expect(
                200,
                send(
                        "POST",
                        root + "/versions/" + version + "/review",
                        Map.of(
                                "privacyPassed",
                                true,
                                "leakagePassed",
                                true,
                                "reason",
                                "人工逐条复核本次测试夹具，仅含无敏感信息的问答，且未混入训练分区样本")));
    }

    /**
     * 构造真实 multipart 请求，不模拟服务响应。
     *
     * @param root 数据集路径。
     * @param key 幂等键。
     * @param filename 原始文件名。
     * @param bytes 实际文件内容。
     * @param options 文本选项。
     * @return 实际响应。
     * @throws Exception HTTP 或编码失败。
     */
    private HttpResponse<String> upload(
            String root,
            String key,
            String filename,
            byte[] bytes,
            Map<String, String> options)
            throws Exception {
        var boundary = "it-" + UUID.randomUUID();
        var output = new ByteArrayOutputStream();
        for (var entry : options.entrySet()) {
            output.write(
                    ("--"
                                    + boundary
                                    + "\r\nContent-Disposition: form-data; name=\""
                                    + entry.getKey()
                                    + "\"\r\n\r\n"
                                    + entry.getValue()
                                    + "\r\n")
                            .getBytes(StandardCharsets.UTF_8));
        }
        output.write(
                ("--"
                                + boundary
                                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                                + filename
                                + "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
        output.write(bytes);
        output.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        return admin.send(
                HttpRequest.newBuilder(uri(root + "/imports"))
                        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .header("Idempotency-Key", key)
                        .header("X-XSRF-TOKEN", csrf())
                        .POST(HttpRequest.BodyPublishers.ofByteArray(output.toByteArray()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 发送真实会话与 CSRF JSON 请求。
     *
     * @param method 方法。
     * @param path 项目路径。
     * @param body 请求体。
     * @return 实际响应。
     * @throws Exception HTTP 失败。
     */
    private HttpResponse<String> send(
            String method,
            String path,
            Object body) throws Exception {
        var builder = HttpRequest.newBuilder(uri(path));

        if (!method.equals("GET")) {
            builder.header("X-XSRF-TOKEN", csrf())
                    .header("Idempotency-Key", UUID.randomUUID().toString());
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }

        return admin.send(
                builder.method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(
                                                JSON.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 读取当前会话的真实 CSRF，不持久化 Cookie。
     *
     * @return 已解码的令牌。
     */
    private String csrf() {
        return ((CookieManager) admin.cookieHandler().orElseThrow())
                .getCookieStore().getCookies().stream()
                        .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                        .map(
                                cookie ->
                                        java.net.URLDecoder.decode(
                                                cookie.getValue(), StandardCharsets.UTF_8))
                        .findFirst()
                        .orElse("");
    }

    /**
     * 检查真实响应状态。
     *
     * @param status 预期状态。
     * @param response 实际响应。
     * @return JSON 结果。
     * @throws Exception 响应解析失败。
     */
    private JsonNode expect(int status, HttpResponse<String> response) throws Exception {
        assertEquals(status, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    /**
     * 构造测试实例地址。
     *
     * @param path 请求路径。
     * @return 测试 URI。
     */
    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    /**
     * 读取只指向专用测试库的连接。
     *
     * @return 专用 JDBC 连接。
     * @throws Exception 测试数据库不可用。
     */
    private static Connection connection() throws Exception {
        var connection =
                DriverManager.getConnection(
                        env("HUB_IT_PG_URL"), env("HUB_IT_PG_USERNAME"), env("HUB_IT_PG_PASSWORD"));
        connection.setSchema(SCHEMA);

        return connection;
    }

    /**
     * 创建专用测试对象客户端。
     *
     * @return 真实测试存储客户端。
     */
    private static MinioClient minio() {
        return MinioClient.builder()
                .endpoint(env("HUB_IT_S3_ENDPOINT"))
                .credentials(env("HUB_IT_S3_ACCESS_KEY"), env("HUB_IT_S3_SECRET_KEY"))
                .build();
    }

    /**
     * 显式测试缺少配置时失败而非跳过，不回显真实值。
     *
     * @param name 环境参数名。
     * @return 实际配置。
     */
    private static String env(String name) {
        var value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), "缺少专用测试参数：" + name);

        return value;
    }

    /** 使用真实生产业务与存储，仅排除与本轮无关的 Redis/Kafka/Nacos。 */
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({
        GovernanceHttpIT.TestApplication.class,
        DatasetController.class,
        DatasetSampleConverter.class,
        DatasetServiceImpl.class,
        DatasetImportService.class,
        DatasetImportTransactions.class,
        DatasetMapper.class,
        DatasetFingerprint.class,
        DatasetFiles.class,
        DatasetObjectStore.class,
        ObjectStorageConfiguration.class
    })
    static class TestApplication {}
}
