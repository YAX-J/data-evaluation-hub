package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.controlplane.config.LeakageProperties;
import com.hub.controlplane.controller.dataset.DatasetController;
import com.hub.controlplane.controller.dataset.DatasetGovernanceController;
import com.hub.controlplane.controller.dataset.DatasetSharingController;
import com.hub.controlplane.controller.dataset.InternalDatasetController;
import com.hub.controlplane.controller.dataset.InternalEvaluationFeedbackController;
import com.hub.controlplane.service.dataset.EvaluationFeedbackService;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.infrastructure.ObjectStorageConfiguration;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.dataset.LeakageMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.dataset.DatasetFiles;
import com.hub.controlplane.service.dataset.DatasetFingerprint;
import com.hub.controlplane.service.dataset.DatasetImportService;
import com.hub.controlplane.service.dataset.DatasetImportTransactions;
import com.hub.controlplane.service.dataset.DatasetImportWorker;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.dataset.DatasetVersionService;
import com.hub.controlplane.service.dataset.LeakageScanTransactions;
import com.hub.controlplane.service.dataset.LeakageScanWorker;
import com.hub.controlplane.service.dataset.LeakageSimilarity;
import com.hub.controlplane.service.impl.dataset.DatasetGovernanceServiceImpl;
import com.hub.controlplane.service.impl.dataset.DatasetServiceImpl;
import com.hub.controlplane.service.impl.dataset.LeakageScanServiceImpl;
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
            // 本测试在上下文关闭前删除专用 Schema，避免整分钟清理线程与拆库并发。
            "spring.session.jdbc.cleanup-cron=-",
            "hub.tasks.worker-enabled=false",
            "hub.governance.secure-cookies=false",
            "hub.governance.bootstrap-enabled=true",
            "hub.governance.bootstrap-username=dataset-test-admin",
            "hub.governance.bootstrap-name=数据集验收管理员",
            "hub.governance.bootstrap-email=dataset@example.test",
            "hub.governance.bootstrap-password=Test-only-Dataset-2026-password",
            "management.endpoint.health.group.readiness.include=readinessState,db,objectStorage",
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,"
                    + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                    + "org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration,"
                    + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"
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
                "hub.governance.service-tokens.hub-eval-engine",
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
                                    "privacyEvidence",
                                    "MANUAL_ATTESTATION",
                                    "noSensitiveFieldsConfirmed",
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
                                "privacyEvidence",
                                "MANUAL_ATTESTATION",
                                "noSensitiveFieldsConfirmed",
                                true,
                                "leakagePassed",
                                true,
                                "reason",
                                "人工逐条复核本次测试夹具，仅含无敏感信息的问答，且未混入训练分区样本")));
        var versions = expect(200, send("GET", root + "/versions?pageSize=100", null));
        for (var item : versions.path("items")) {
            if (item.path("id").asText().equals(version)
                    && item.path("splits").path("TRAIN").asLong() == 0) {
                scan(root, version);
            }
        }
    }

    /**
     * 在测试专用桶制造回流暂存源丢失，验证真实失败、幂等重放、重试、治理与跨项目隔离。
     *
     * @throws Exception HTTP、对象存储或测试库失败。
     */
    @Test
    void recoversFeedbackAfterSourceLoss() throws Exception {
        String project = project();
        String dataset = dataset(project);
        String root = "/api/v1/projects/" + project + "/datasets/" + dataset;
        var input = "{\"id\":\"case-1\",\"prompt\":\"1+1=?\",\"reference\":\"2\"}\n";
        var queued = expect(200, upload(root, "source", "case.jsonl", input.getBytes(StandardCharsets.UTF_8),
                Map.of("version", "source", "split", "EVAL")));
        executeNext();
        String source = expect(200, send("GET", root + "/imports/" + queued.path("id").asText(), null))
                .required("outputVersionId").asText();
        approve(root, source);
        expect(200, send("POST", root + "/versions/" + source + "/publish", Map.of()));
        var transfer = Map.of("evalTaskId", "run", "sourceDatasetId", dataset, "sourceVersionId", source,
                "targetDatasetId", dataset, "tagsBySample", Map.of("case-1", List.of("LOW_SCORE")));
        var lookup = Map.of("evalTaskId", "run", "samples", Map.of("case-1", ""));
        var first = expect(200, reporting(project, "feedback", "first", transfer));
        assertEquals(first.required("id"), expect(200, reporting(project, "feedback", "first", transfer)).required("id"));
        expect(409, reporting(project, "feedback", "duplicate", transfer));
        var lease = context.getBean(TaskService.class)
                .claim(new TaskClaimRequest("feedback-loss", List.of(TaskType.DATASET_IMPORT)));
        assertEquals(project, lease.getProjectId());
        assertEquals(first.required("importTaskId").asText(), lease.getTask().getId());
        var store = context.getBean(DatasetObjectStore.class);
        String key = (String) lease.getPayload().get("sourceKey");
        assertTrue(key.startsWith(store.prefix(project, dataset, first.required("id").asText()) + "source-"));
        store.remove(key, (String) lease.getPayload().get("sourceVersionId"));
        worker().execute(lease);
        var failure = expect(200, reporting(project, "feedback-progress", "lookup", lookup)).required(0);
        assertEquals("FAILED", failure.required("importStatus").asText());
        assertTrue(failure.required("error").asText().startsWith("IMPORT_"));
        assertEquals(1L, context.getBean(TaskMapper.class).operations(project).getFeedbackFailures());
        assertTrue(expect(200, reporting(project(), "feedback-progress", "lookup", lookup)).isEmpty());
        assertEquals(first.required("id"), expect(200, reporting(project, "feedback", "first", transfer)).required("id"));

        var retry = expect(200, reporting(project, "feedback", "retry", transfer));
        String version = retry.required("id").asText();
        assertFalse(version.equals(first.required("id").asText()));
        executeNext();
        var draft = expect(200, reporting(project, "feedback-progress", "lookup", lookup)).required(0);
        assertEquals("SUCCEEDED", draft.required("importStatus").asText());
        assertEquals(version, draft.required("versionId").asText());
        assertEquals("DRAFT", draft.required("versionStatus").asText());
        String path = root + "/versions/" + version;
        expect(409, send("POST", path + "/publish", Map.of()));
        var sample = expect(200, send("GET", path + "/samples", null)).required("items").required(0);
        assertEquals("case-1", sample.required("id").asText());
        assertEquals("EVAL", sample.required("split").asText());
        assertEquals("2", sample.required("payload").required("reference").asText());
        approve(root, version);
        expect(200, send("POST", path + "/publish", Map.of()));
        var published = expect(200, reporting(project, "feedback-progress", "lookup", lookup)).required(0);
        assertEquals("PUBLISHED", published.required("versionStatus").asText());
        assertEquals(3, expect(200, send("GET", root + "/versions", null)).required("total").asInt());
    }

    /**
     * 携带真实登录会话、评测服务身份和防伪令牌调用回流接口。
     *
     * @param project 项目。
     * @param operation 回流操作。
     * @param key 重放键。
     * @param body 内部请求。
     * @return 控制面响应。
     * @throws Exception 请求失败。
     */
    private HttpResponse<String> reporting(String project, String operation, String key, Object body) throws Exception {
        var endpoint = "/internal/v1/projects/" + project + "/evaluation-reporting/" + operation;
        return admin.send(HttpRequest.newBuilder(uri(endpoint))
                .header("X-Hub-Service", "hub-eval-engine")
                .header("X-Hub-Service-Token", "dataset-test-service-token-for-isolation-2026")
                .header("X-XSRF-TOKEN", csrf())
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** 真实分片中混入 5% 精确及近重复时均检出，人工复核不能覆盖失败。 */
    @Test
    void detectsFivePercentCrossSplitLeakageAndBlocksPublish() throws Exception {
        String project = project();
        String root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        String text = "训练数据中的黄金问答必须严格隔离，避免污染正式评测的最终结果。";
        String train = importFixture(root, "train", "TRAIN", fixture("train", text));
        approve(root, train);
        expect(200, send("POST", root + "/versions/" + train + "/publish", Map.of()));
        expect(409, evaluationReference(root, train, "EVAL_WRITE", true, admin));
        expect(409, evaluationReference(root, train, "GATE_WRITE", true, admin));
        for (String mode : List.of("exact", "near")) {
            var source = new StringBuilder();
            for (int index = 0; index < 20; index++) {
                source.append(
                        fixture(
                                "candidate-" + index,
                                index == 0
                                        ? text + (mode.equals("near") ? "！" : "")
                                        : "astronomy orbit unique planet position " + index));
            }
            String version = importFixture(root, mode, "EVAL", source.toString());
            scan(root, version);
            var report =
                    expect(
                            200,
                            send("GET", root + "/versions/" + version + "/leakage-scans", null));
            assertEquals("FAILED", report.path("status").asText());
            assertEquals(0.05, report.path("pollutionRate").asDouble(), 1e-9);
            assertEquals(20, report.path("scannedCount").asLong());
            var matches =
                    expect(
                            200,
                            send(
                                    "GET",
                                    root
                                            + "/versions/"
                                            + version
                                            + "/leakage-scans/"
                                            + report.path("taskId").asText()
                                            + "/matches?pageSize=1",
                                    null));
            assertEquals(1, matches.path("total").asLong());
            assertEquals(
                    mode.equals("exact") ? "EXACT" : "NGRAM",
                    matches.path("items").get(0).path("method").asText());
            var reviewed =
                    expect(
                            200,
                            send(
                                    "POST",
                                    root + "/versions/" + version + "/review",
                                    Map.of(
                                            "privacyPassed",
                                            true,
                                            "privacyEvidence",
                                            "MANUAL_ATTESTATION",
                                            "noSensitiveFieldsConfirmed",
                                            true,
                                            "leakagePassed",
                                            true,
                                            "reason",
                                            "人工不能覆盖自动失败")));
            assertEquals("FAILED", reviewed.path("leakageStatus").asText());
            expect(409, send("POST", root + "/versions/" + version + "/publish", Map.of()));
        }
    }

    /** 共享只开放审批的发布版本，源私有草稿、写接口和撤回后的样本均拒绝。 */
    @Test
    void sharesOnlyApprovedSnapshotAndRevokesExistingReadonlyReference() throws Exception {
        String source = project();
        String sourceDataset = dataset(source);
        String root = "/api/v1/projects/" + source + "/datasets/" + sourceDataset;
        String version =
                importFixture(root, "share", "EVAL", fixture("public", "经人工确认没有敏感信息的公开问答"));
        expect(
                409,
                send(
                        "POST",
                        root + "/sharing-requests",
                        Map.of(
                                "versionId",
                                version,
                                "targetVisibility",
                                "PUBLIC",
                                "reason",
                                "未完成隐私审核必须拒绝")));
        approve(root, version);
        expect(200, send("POST", root + "/versions/" + version + "/publish", Map.of()));
        expect(200, evaluationReference(root, version, "EVAL_WRITE", true, admin));
        expect(200, evaluationReference(root, version, "GATE_WRITE", true, admin));
        expect(403, evaluationReference(root, version, "EVAL_WRITE", false, admin));
        expect(
                401,
                evaluationReference(root, version, "EVAL_WRITE", true, HttpClient.newHttpClient()));
        String target = project();
        String targetRoot = "/api/v1/projects/" + target;
        var body =
                Map.of(
                        "sourceProjectId",
                        source,
                        "sourceDatasetId",
                        sourceDataset,
                        "sourceVersionId",
                        version);
        expect(403, send("POST", targetRoot + "/dataset-references", body));
        var request =
                expect(
                        200,
                        send(
                                "POST",
                                root + "/sharing-requests",
                                Map.of(
                                        "versionId",
                                        version,
                                        "targetVisibility",
                                        "SHARED",
                                        "reason",
                                        "隐私审核通过，申请只读共享")));
        expect(
                200,
                send(
                        "POST",
                        root + "/sharing-requests/" + request.path("id").asText() + "/decision",
                        Map.of("approved", true, "reason", "审核脱敏与版本范围后批准")));
        var catalog = expect(200, send("GET", targetRoot + "/shared-datasets", null));
        assertEquals(version, catalog.path("items").get(0).path("versionId").asText());
        String draft = importFixture(root, "private-draft", "EVAL", fixture("private", "未审批的私有草稿"));
        var original = admin;
        var consumer = targetOnlyDeveloper(target);

        try {
            admin = consumer;
            expect(403, send("GET", root + "/versions/" + version + "/samples", null));
            expect(403, send("GET", root + "/lineage", null));
            expect(403, send("GET", root + "/versions/" + version + "/leakage-scans", null));
            expect(403, send("POST", root + "/versions/" + version + "/publish", Map.of()));
            expect(
                    403,
                    send(
                            "POST",
                            root + "/versions/" + version + "/review",
                            Map.of(
                                    "privacyPassed",
                                    true,
                                    "privacyEvidence",
                                    "MANUAL_ATTESTATION",
                                    "noSensitiveFieldsConfirmed",
                                    true,
                                    "leakagePassed",
                                    true,
                                    "reason",
                                    "不能修改源版本")));
            String reference =
                    expect(200, send("POST", targetRoot + "/dataset-references", body))
                            .path("id")
                            .asText();
            var samples =
                    expect(
                            200,
                            send(
                                    "GET",
                                    targetRoot + "/dataset-references/" + reference + "/samples",
                                    null));
            assertEquals("public", samples.path("items").get(0).path("id").asText());
            assertFalse(samples.toString().contains("objectKey"));
            expect(
                    404,
                    send(
                            "GET",
                            targetRoot
                                    + "/datasets/"
                                    + sourceDataset
                                    + "/versions/"
                                    + version
                                    + "/samples",
                            null));
            expect(
                    404,
                    send(
                            "POST",
                            targetRoot
                                    + "/datasets/"
                                    + sourceDataset
                                    + "/versions/"
                                    + version
                                    + "/publish",
                            Map.of()));
            expect(
                    403,
                    send(
                            "POST",
                            targetRoot + "/dataset-references",
                            Map.of(
                                    "sourceProjectId",
                                    source,
                                    "sourceDatasetId",
                                    sourceDataset,
                                    "sourceVersionId",
                                    draft)));
            admin = original;
            expect(204, send("POST", root + "/sharing/revoke", Map.of()));
            admin = consumer;
            expect(
                    403,
                    send(
                            "GET",
                            targetRoot + "/dataset-references/" + reference + "/samples",
                            null));
            assertEquals(
                    0,
                    expect(200, send("GET", targetRoot + "/shared-datasets", null))
                            .path("total")
                            .asLong());
        } finally {
            admin = original;
        }
    }

    /** 新训练版本使旧扫描失效，旧租约无法提交，重领可完成实际扫描。 */
    @Test
    void invalidatesBaselineAndFencesExpiredScanner() throws Exception {
        String project = project();
        String root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        String eval =
                importFixture(
                        root,
                        "candidate",
                        "EVAL",
                        fixture("candidate", "清洁的评测问题") + fixture("candidate-2", "第二条不相交的评测内容"));
        expect(
                200,
                send(
                        "POST",
                        root + "/versions/" + eval + "/review",
                        Map.of(
                                "privacyPassed",
                                true,
                                "privacyEvidence",
                                "MANUAL_ATTESTATION",
                                "noSensitiveFieldsConfirmed",
                                true,
                                "leakagePassed",
                                true,
                                "reason",
                                "固定测试夹具隐私复核")));
        String stableKey = UUID.randomUUID().toString();
        var originalScan = expect(200, submitScan(root, eval, stableKey));
        scanWorker()
                .execute(
                        context.getBean(TaskService.class)
                                .claim(
                                        new TaskClaimRequest(
                                                "initial-baseline-scan",
                                                List.of(TaskType.LEAKAGE_SCAN))));
        String train =
                importFixture(root, "baseline", "TRAIN", fixture("baseline", "另一个完全不同的训练领域文本"));
        approve(root, train);
        expect(200, send("POST", root + "/versions/" + train + "/publish", Map.of()));
        assertEquals(
                originalScan.path("id"), expect(200, submitScan(root, eval, stableKey)).path("id"));
        expect(409, submitScan(root, train, stableKey));
        expect(409, send("POST", root + "/versions/" + eval + "/publish", Map.of()));
        var queued =
                expect(200, send("POST", root + "/versions/" + eval + "/leakage-scans", Map.of()));
        var tasks = context.getBean(TaskService.class);
        var stale = tasks.claim(new TaskClaimRequest("stale-scan", List.of(TaskType.LEAKAGE_SCAN)));
        context.getBean(LeakageScanTransactions.class).checkpoint(stale, 1, null);

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                "UPDATE async_tasks SET lease_until=now()-interval '1 second' WHERE task_id=?")) {
            statement.setString(1, queued.path("id").asText());
            statement.executeUpdate();
        }
        var current =
                tasks.claim(new TaskClaimRequest("current-scan", List.of(TaskType.LEAKAGE_SCAN)));
        scanWorker().execute(stale);
        assertEquals(
                1,
                expect(200, send("GET", root + "/versions/" + eval + "/leakage-scans", null))
                        .path("scannedCount")
                        .asLong());
        scanWorker().execute(current);
        expect(200, send("POST", root + "/versions/" + eval + "/publish", Map.of()));
        assertEquals(
                originalScan.path("id"), expect(200, submitScan(root, eval, stableKey)).path("id"));
    }

    /** 完整血缘包含上游和下游，跨项目资源 ID 不会混入图谱。 */
    @Test
    void returnsCompleteDirectedLineageAndRejectsCyclesInDatabase() throws Exception {
        String project = project();
        String root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        String parent = importFixture(root, "root", "EVAL", fixture("root", "无污染的父版本"));
        approve(root, parent);
        expect(200, send("POST", root + "/versions/" + parent + "/publish", Map.of()));
        var upload =
                expect(
                        200,
                        upload(
                                root,
                                UUID.randomUUID().toString(),
                                "child.jsonl",
                                fixture("child", "无污染的子版本").getBytes(StandardCharsets.UTF_8),
                                Map.of(
                                        "version",
                                        "child",
                                        "split",
                                        "EVAL",
                                        "parentVersionId",
                                        parent)));
        executeNext();
        String child =
                expect(200, send("GET", root + "/imports/" + upload.path("id").asText(), null))
                        .path("outputVersionId")
                        .asText();
        var graph =
                expect(
                        200,
                        send(
                                "GET",
                                root + "/lineage?versionId=" + child + "&direction=UPSTREAM",
                                null));
        assertEquals(2, graph.path("nodes").size());
        assertEquals(1, graph.path("edges").size());
        assertEquals(parent, graph.path("edges").get(0).path("source").asText());
        assertEquals(
                1,
                expect(
                                200,
                                send(
                                        "GET",
                                        root
                                                + "/lineage?versionId="
                                                + child
                                                + "&direction=DOWNSTREAM",
                                        null))
                        .path("nodes")
                        .size());
        expect(422, send("GET", root + "/lineage?direction=INVALID", null));
        String last = child;

        try (var connection = connection()) {
            for (int index = 0; index < 25; index++) {
                String next = UUID.randomUUID().toString();

                try (var statement =
                        connection.prepareStatement(
                                """
                                    INSERT INTO dataset_versions(version_id,project_id,dataset_id,version)
                                    SELECT ?,project_id,dataset_id,? FROM dataset_versions WHERE version_id=?
                                    \
                                    """)) {
                    statement.setString(1, next);
                    statement.setString(2, "lineage-" + index);
                    statement.setString(3, child);
                    assertEquals(1, statement.executeUpdate());
                }

                try (var statement =
                        connection.prepareStatement(
                                """
                                    INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,operator_version,run_id)
                                    VALUES (?,?,?,?, 'fixture@1','fixture')
                                    \
                                    """)) {
                    statement.setString(1, UUID.randomUUID().toString());
                    statement.setString(2, project);
                    statement.setString(3, last);
                    statement.setString(4, next);
                    statement.executeUpdate();
                }
                last = next;
            }

            try (var statement =
                    connection.prepareStatement(
                            """
                                INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,operator_version,run_id)
                                VALUES (?,?,?,?, 'cycle@1','cycle')
                                \
                                """)) {
                statement.setString(1, UUID.randomUUID().toString());
                statement.setString(2, project);
                statement.setString(3, last);
                statement.setString(4, child);
                assertEquals(
                        "23514",
                        assertThrows(SQLException.class, statement::executeUpdate).getSQLState());
            }
        }
        var full =
                expect(
                        200,
                        send(
                                "GET",
                                root + "/lineage?versionId=" + last + "&direction=UPSTREAM",
                                null));
        assertEquals(27, full.path("nodes").size());
        assertEquals(26, full.path("edges").size());

        try (var connection = connection();
                var statement =
                        connection.prepareStatement(
                                """
                                    INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,operator_version,run_id)
                                    VALUES (?,?,?,?, 'test@1','test')
                                    \
                                    """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, project);
            statement.setString(3, child);
            statement.setString(4, child);
            assertEquals(
                    "23514",
                    assertThrows(SQLException.class, statement::executeUpdate).getSQLState());
        }
    }

    /** 计算预算超限与主动取消都不生成通过报告，也不能绕过发布。 */
    @Test
    void failsClosedOnComparisonBudgetAndCancellation() throws Exception {
        String project = project();
        String root = "/api/v1/projects/" + project + "/datasets/" + dataset(project);
        String train =
                importFixture(
                        root, "train", "TRAIN", fixture("t1", "训练内容一") + fixture("t2", "训练内容二"));
        approve(root, train);
        expect(200, send("POST", root + "/versions/" + train + "/publish", Map.of()));
        String eval = importFixture(root, "eval", "EVAL", fixture("e1", "独立的评测内容"));
        assertTrue(
                expect(200, send("GET", root + "/versions/" + eval + "/leakage-scans", null))
                        .isNull());
        var queued =
                expect(200, send("POST", root + "/versions/" + eval + "/leakage-scans", Map.of()));
        var lease =
                context.getBean(TaskService.class)
                        .claim(new TaskClaimRequest("budget-test", List.of(TaskType.LEAKAGE_SCAN)));
        var policy = context.getBean(LeakageProperties.class);
        long previous = policy.getMaxComparisons();

        try {
            policy.setMaxComparisons(1);
            scanWorker().execute(lease);
        } finally {
            policy.setMaxComparisons(previous);
        }
        var task =
                expect(
                        200,
                        send(
                                "GET",
                                "/api/v1/projects/"
                                        + project
                                        + "/tasks/"
                                        + queued.path("id").asText(),
                                null));
        assertEquals("FAILED", task.path("status").asText());
        assertEquals("LEAKAGE_COMPARISON_LIMIT", task.path("error").asText());
        expect(409, send("POST", root + "/versions/" + eval + "/publish", Map.of()));
        queued = expect(200, send("POST", root + "/versions/" + eval + "/leakage-scans", Map.of()));
        String taskPath = "/api/v1/projects/" + project + "/tasks/" + queued.path("id").asText();
        expect(200, send("POST", taskPath + "/cancel", Map.of()));
        assertEquals("CANCELLED", expect(200, send("GET", taskPath, null)).path("status").asText());
        assertTrue(
                expect(200, send("GET", root + "/versions/" + eval + "/leakage-scans", null))
                        .path("pollutionRate")
                        .isNull());
    }

    /**
     * 通过真实受保护内部协议校验套件分区与双重身份。
     *
     * @param root 数据集路径。
     * @param version 固定版本。
     * @param permission 评测或门禁权限。
     * @param service 是否附带正确服务身份。
     * @param client 原始用户会话或无会话客户端。
     * @return 实际 HTTP 响应。
     * @throws Exception 网络失败。
     */
    private HttpResponse<String> evaluationReference(
            String root,
            String version,
            String permission,
            boolean service,
            HttpClient client)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(
                        uri(
                                root.replace("/api/v1/", "/internal/v1/")
                                        + "/versions/"
                                        + version
                                        + "/evaluation-reference?permission="
                                        + permission));

        if (service) {
            builder.header("X-Hub-Service", "hub-eval-engine");
            builder.header("X-Hub-Service-Token", "dataset-test-service-token-for-isolation-2026");
        }

        return client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 创建仅属于目标项目的真实开发者会话，用于验证共享不转授源权限。
     *
     * @param project 目标项目。
     * @return 仅有目标权限的会话。
     * @throws Exception 实际账号或登录失败。
     */
    private HttpClient targetOnlyDeveloper(String project) throws Exception {
        String username = "shared-reader-" + UUID.randomUUID();
        String email = username + "@example.test";
        String password = "Test-only-shared-reader-2026";
        expect(
                200,
                send(
                        "POST",
                        "/api/v1/users",
                        Map.of(
                                "username",
                                username,
                                "name",
                                "目标项目开发者",
                                "email",
                                email,
                                "password",
                                password,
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
                            Map.of("username", username, "password", password)));

            return admin;
        } finally {
            admin = original;
        }
    }

    /**
     * 生成不含 PII 的 JSONL 夹具。
     *
     * @param id 样本标识。
     * @param prompt 样本内容。
     * @return JSONL 行。
     * @throws Exception 编码失败。
     */
    private String fixture(String id, String prompt) throws Exception {
        return JSON.writeValueAsString(Map.of("id", id, "payload", Map.of("prompt", prompt)))
                + "\n";
    }

    /**
     * 导入真实测试分片并返回完成草稿。
     *
     * @param root 数据集路径。
     * @param version 版本名称。
     * @param split 分区。
     * @param content JSONL 夹具。
     * @return 真实版本标识。
     * @throws Exception 导入失败。
     */
    private String importFixture(
            String root,
            String version,
            String split,
            String content)
            throws Exception {
        var task =
                expect(
                        200,
                        upload(
                                root,
                                UUID.randomUUID().toString(),
                                "fixture.jsonl",
                                content.getBytes(StandardCharsets.UTF_8),
                                Map.of("version", version, "split", split)));
        executeNext();

        return expect(200, send("GET", root + "/imports/" + task.path("id").asText(), null))
                .path("outputVersionId")
                .asText();
    }

    /**
     * 使用稳定幂等键提交真实扫描，验证基线变化和发布后的重放语义。
     *
     * @param root 数据集路径。
     * @param version 候选版本。
     * @param key 固定提交键。
     * @return 真实 HTTP 响应。
     * @throws Exception 网络失败。
     */
    private HttpResponse<String> submitScan(
            String root,
            String version,
            String key)
            throws Exception {
        return admin.send(
                HttpRequest.newBuilder(uri(root + "/versions/" + version + "/leakage-scans"))
                        .header("X-XSRF-TOKEN", csrf())
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 真实领取并执行版本扫描，运行路径不使用模拟存储或数据库。
     *
     * @param root 数据集路径。
     * @param version 候选版本。
     * @throws Exception HTTP 或真实执行失败。
     */
    private void scan(String root, String version) throws Exception {
        expect(200, send("POST", root + "/versions/" + version + "/leakage-scans", Map.of()));
        var lease =
                context.getBean(TaskService.class)
                        .claim(
                                new TaskClaimRequest(
                                        "d3-test-scan", List.of(TaskType.LEAKAGE_SCAN)));
        assertTrue(lease != null);
        scanWorker().execute(lease);
        var report =
                expect(200, send("GET", root + "/versions/" + version + "/leakage-scans", null));
        assertTrue(
                List.of("PASSED", "FAILED").contains(report.path("status").asText()),
                report.toString());
    }

    /**
     * 使用全部真实依赖构造受控扫描驱动器。
     *
     * @return 手动驱动的真实扫描 Worker。
     */
    private LeakageScanWorker scanWorker() {
        return new LeakageScanWorker(
                context.getBean(TaskService.class),
                context.getBean(TaskMapper.class),
                context.getBean(LeakageMapper.class),
                context.getBean(DatasetSampleReader.class),
                context.getBean(LeakageSimilarity.class),
                context.getBean(LeakageScanTransactions.class),
                context.getBean(LeakageProperties.class),
                List.of(),
                context.getBean(ExecutorService.class));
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
        DatasetGovernanceController.class,
        DatasetSharingController.class,
        InternalDatasetController.class,
        InternalEvaluationFeedbackController.class,
        EvaluationFeedbackService.class,
        DatasetVersionService.class,
        DatasetSampleReader.class,
        LeakageSimilarity.class,
        LeakageScanTransactions.class,
        LeakageScanServiceImpl.class,
        DatasetGovernanceServiceImpl.class,
        DatasetSampleConverter.class,
        DatasetServiceImpl.class,
        DatasetImportService.class,
        DatasetImportTransactions.class,
        DatasetFingerprint.class,
        DatasetFiles.class,
        DatasetObjectStore.class,
        ObjectStorageConfiguration.class
    })
    static class TestApplication {}
}
