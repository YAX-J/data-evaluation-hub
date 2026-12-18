package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.entity.dataset.LineageEntity;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 显式 database-it profile 下使用专用测试数据库验证 PostgreSQL 真实约束，不使用 H2 替代。 */
class PostgresSchemaIT {

    /** 控制面当前迁移总数，新建与从 V1 升级共用同一预期。 */
    private static final int CONTROL_MIGRATIONS = 17;

    /** 只在本次测试中创建的随机 Schema，清理时不触碰业务表。 */
    private static final Map<String, String> SCHEMAS = new LinkedHashMap<>();

    /** 专门用于集成测试的数据库连接地址。 */
    private static String jdbcUrl;

    /** 具有测试 Schema 创建权限的账号。 */
    private static String username;

    /** 测试账号密码，不记录到输出。 */
    private static String password;

    /**
     * 在专用测试数据库为三个服务建立临时 Schema 并执行各自迁移。
     *
     * @throws Exception 连接或迁移失败时由测试框架报告。
     */
    @BeforeAll
    static void migrateSchemas() throws Exception {
        jdbcUrl = System.getenv("HUB_IT_PG_URL");
        username = System.getenv("HUB_IT_PG_USERNAME");
        password = System.getenv("HUB_IT_PG_PASSWORD");
        assertNotNull(
                jdbcUrl,
                "database-it requires HUB_IT_PG_URL pointing to a dedicated test database");
        assertNotNull(username, "database-it requires HUB_IT_PG_USERNAME");
        assertNotNull(password, "database-it requires HUB_IT_PG_PASSWORD");
        Path repository =
                Path.of(System.getProperty("hub.repo-root", "..")).toAbsolutePath().normalize();
        for (var entry :
                Map.of(
                                "control",
                                "hub-control-plane",
                                "pipeline",
                                "hub-pipeline",
                                "eval",
                                "hub-eval-engine")
                        .entrySet()) {
            String schema =
                    "it_hub_"
                            + entry.getKey()
                            + "_"
                            + UUID.randomUUID().toString().replace("-", "");

            try (var connection = DriverManager.getConnection(jdbcUrl, username, password);
                    var statement = connection.createStatement()) {
                statement.execute("CREATE SCHEMA \"" + schema + "\"");
            }
            SCHEMAS.put(entry.getKey(), schema);
            var flyway =
                    Flyway.configure()
                            .dataSource(jdbcUrl, username, password)
                            .defaultSchema(schema)
                            .schemas(schema)
                            .createSchemas(false)
                            .cleanDisabled(true)
                            .locations(
                                    "filesystem:"
                                            + repository
                                                    .resolve(entry.getValue())
                                                    .resolve("src/main/resources/db/migration"))
                            .validateMigrationNaming(true)
                            .load();
            int expectedMigrations = switch (entry.getKey()) {
                case "control" -> CONTROL_MIGRATIONS;
                case "pipeline" -> 3;
                case "eval" -> 12;
                default -> throw new IllegalArgumentException("未知服务迁移目录");
            };
            assertEquals(expectedMigrations, flyway.migrate().migrationsExecuted);
            assertEquals(0, flyway.migrate().migrationsExecuted, "重复启动不应重新执行已完成迁移");
        }
        try (var control = connection("control")) {
            verifyOperationsIndexes(control);
        }
    }

    /**
     * 验证 V16 两个监控窗口的部分索引均已挂到当前 Schema 的任务表，且可供查询使用。
     *
     * @param connection 已定位到待验控制面 Schema 的连接。
     * @throws SQLException 无法读取索引元数据。
     */
    private static void verifyOperationsIndexes(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("""
                        SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid
                        WHERE i.indrelid='async_tasks'::regclass AND i.indisvalid AND i.indisready
                          AND i.indpred IS NOT NULL
                          AND c.relname IN ('async_tasks_operations_active_idx', 'async_tasks_operations_recent_idx')
                        """)) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
    }

    /**
     * 验证正常发布及发布后的更新和删除保护。
     *
     * @throws Exception JDBC 调用失败时由测试框架报告。
     */
    @Test
    void publishesVersionAndRejectsSnapshotMutation() throws Exception {
        try (var connection = connection("control")) {
            controlFixtures(connection);
            publish(connection, "child");
            rejected(
                    connection,
                    "UPDATE dataset_versions SET storage_uri='s3://changed' WHERE"
                            + " version_id='child'",
                    "23514");
            rejected(connection, "DELETE FROM dataset_versions WHERE version_id='child'", "23514");
        }
    }

    /**
     * 超额真实推理允许失败结算，不能提交成功或突破存储预占。
     *
     * @throws SQLException 迁移约束或测试数据异常。
     */
    @Test
    void recordsInferenceOverageWithoutAllowingSuccess() throws SQLException {
        try (var connection = connection("control")) {
            controlFixtures(connection);
            execute(connection, """
                    INSERT INTO user_accounts(subject_id,username,display_name,email,password_hash)
                    VALUES ('actor','actor','Actor','actor@example.test','fixture')
                    """);
            execute(connection, """
                    INSERT INTO quota_reservations(reservation_id,project_id,subject_id,request_key,
                        storage_bytes,tokens,month,permission)
                    VALUES ('r','p1','actor','key',0,10,'2026-12','EVAL_WRITE')
                    """);
            execute(connection, """
                    INSERT INTO async_tasks(task_id,project_id,created_by,name,type,priority,status,idempotency_key,
                        request_hash,payload,quota_reservation_id,worker_id,lease_hash,lease_until)
                    VALUES ('t','p1','actor','task','EVALUATION',0,'RUNNING','key',repeat('a',64),
                        '{"kind":"sut-inference-v1"}','r','worker',repeat('a',64),now())
                    """);
            execute(connection, "UPDATE async_tasks SET actual_tokens=12 WHERE task_id='t'");
            rejected(connection, "UPDATE async_tasks SET actual_storage_bytes=1 WHERE task_id='t'", "23514");
            rejected(connection, """
                    UPDATE async_tasks SET status='SUCCEEDED',progress=100,worker_id=NULL,lease_until=NULL
                    WHERE task_id='t'
                    """, "23514");
            execute(connection, """
                    UPDATE async_tasks SET status='FAILED',worker_id=NULL,lease_until=NULL WHERE task_id='t'
                    """);
            execute(connection, """
                    UPDATE quota_reservations SET settled=true,actual_tokens=12,actual_storage_bytes=0
                    WHERE reservation_id='r'
                    """);
        }
    }

    /**
     * 在独立 Schema 中从真实 V1 升级，验证历史成员角色兼容和迁移幂等。
     *
     * @throws SQLException 专用测试数据库不可用。
     */
    @Test
    void upgradesLegacyRolesWithoutChangingV1() throws SQLException {
        String schema = "it_f2_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Path repository =
                Path.of(System.getProperty("hub.repo-root", "..")).toAbsolutePath().normalize();
        String location =
                "filesystem:"
                        + repository.resolve("hub-control-plane/src/main/resources/db/migration");

        try (var connection = DriverManager.getConnection(jdbcUrl, username, password);
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA \"" + schema + "\"");

            try {
                var first =
                        Flyway.configure()
                                .dataSource(jdbcUrl, username, password)
                                .defaultSchema(schema)
                                .schemas(schema)
                                .createSchemas(false)
                                .locations(location)
                                .target("1")
                                .load();
                assertEquals(1, first.migrate().migrationsExecuted);
                connection.setSchema(schema);
                statement.execute("INSERT INTO projects(project_id,name) VALUES ('legacy','旧项目')");
                statement.execute(
                        """
                            INSERT INTO project_members(project_id,subject_id,role)
                            VALUES ('legacy','admin','ADMIN'),('legacy','editor','EDITOR'),('legacy',
                            'viewer','VIEWER')\
                            """);
                statement.execute(
                        """
                            INSERT INTO datasets(dataset_id,project_id,name,modality)
                            VALUES ('legacy-data','legacy','旧资产','TEXT')\
                            """);
                statement.execute(
                        """
                            INSERT INTO dataset_versions(version_id,project_id,dataset_id,version,status,content_hash,
                                storage_uri,sample_count,eval_count,privacy_status,leakage_status,published_at)
                            VALUES ('legacy-published','legacy','legacy-data','v1','PUBLISHED',repeat('a',64),
                                's3://legacy/private/manifest.json',1,1,'PASSED','PASSED',now())
                            \
                            """);
                var upgraded =
                        Flyway.configure()
                                .dataSource(jdbcUrl, username, password)
                                .defaultSchema(schema)
                                .schemas(schema)
                                .createSchemas(false)
                                .locations(location)
                                .load();
                assertEquals(CONTROL_MIGRATIONS - 1, upgraded.migrate().migrationsExecuted);
                assertEquals(0, upgraded.migrate().migrationsExecuted);
                verifyOperationsIndexes(connection);

                try (var published =
                        statement.executeQuery(
                                """
                                    SELECT status,import_complete
                                    FROM dataset_versions
                                    WHERE version_id='legacy-published'\
                                    """)) {
                    assertTrue(published.next());
                    assertEquals("PUBLISHED", published.getString(1));
                    assertTrue(published.getBoolean(2), "升级不能修改或破坏历史已发布快照");
                }

                try (var rows =
                        statement.executeQuery(
                                "SELECT role FROM project_members ORDER BY subject_id")) {
                    assertTrue(rows.next());
                    assertEquals("PROJECT_ADMIN", rows.getString(1));
                    assertTrue(rows.next());
                    assertEquals("DEVELOPER", rows.getString(1));
                    assertTrue(rows.next());
                    assertEquals("VIEWER", rows.getString(1));
                }
            } finally {
                assertTrue(schema.matches("it_f2_upgrade_[a-f0-9]{32}"));
                statement.execute("DROP SCHEMA \"" + schema + "\" CASCADE");
            }
        }
    }

    /**
     * 验证同项目复合外键、共享审批及字段约束，而不把业务权限交给前端。
     *
     * @throws Exception JDBC 调用失败时由测试框架报告。
     */
    @Test
    void rejectsCrossProjectVersionsAndUnsafeSharing() throws Exception {
        try (var connection = connection("control")) {
            controlFixtures(connection);
            execute(connection, "INSERT INTO projects(project_id,name) VALUES ('p2','Other')");
            rejected(
                    connection,
                    """
                        INSERT INTO dataset_versions(version_id,project_id,dataset_id,version)
                        VALUES ('bad','p2','d','1')\
                        """,
                    "23503");
            rejected(
                    connection,
                    "UPDATE datasets SET visibility='PUBLIC' WHERE dataset_id='d'",
                    "23514");
            rejected(
                    connection,
                    "UPDATE dataset_versions SET content_hash='invalid' WHERE version_id='child'",
                    "23514");
            // 新写入的隐私通过状态必须带证据；历史行由 NOT VALID 跳过，但更新行仍强制。
            rejected(
                    connection,
                    "UPDATE dataset_versions SET privacy_status='PASSED' WHERE version_id='parent'",
                    "23514");
            rejected(
                    connection,
                    "INSERT INTO projects(project_id,name) VALUES ('','blank')",
                    "23514");
            rejected(
                    connection,
                    """
                        INSERT INTO datasets(dataset_id,project_id,name,modality)
                        VALUES ('null-name','p1',NULL,'TEXT')\
                        """,
                    "23502");
            rejected(
                    connection,
                    "UPDATE dataset_versions SET status='PUBLISHED' WHERE version_id='child'",
                    "23514");
        }
    }

    /**
     * 验证血缘自环及发布后的血缘插入、修改和删除均被拒绝。
     *
     * @throws Exception JDBC 调用失败时由测试框架报告。
     */
    @Test
    void freezesPublishedLineage() throws Exception {
        try (var connection = connection("control")) {
            controlFixtures(connection);
            execute(
                    connection,
                    """
                        INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,
                        operator_version,run_id)
                        VALUES ('edge','p1','parent','child','op@1','run')\
                        """);
            rejected(
                    connection,
                    """
                        INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,
                        operator_version,run_id)
                        VALUES ('self','p1','child','child','op@1','run')\
                        """,
                    "23514");
            publish(connection, "child");
            rejected(connection, "DELETE FROM lineage_edges WHERE edge_id='edge'", "23514");
            rejected(
                    connection,
                    "UPDATE lineage_edges SET run_id='changed' WHERE edge_id='edge'",
                    "23514");
            rejected(
                    connection,
                    """
                        INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,
                        operator_version,run_id)
                        VALUES ('later','p1','parent','child','op@2','run2')\
                        """,
                    "23514");
        }
    }

    /**
     * 验证实际 Mapper 保留回流血缘，且早创建的版本不能将难例池分支回退。
     *
     * @throws Exception 测试数据或 Mapper 执行失败。
     */
    @Test
    void tracksFeedbackLineageAndAdvancesPublishedBranch() throws Exception {
        String resource = "mapper/dataset/DatasetMapper.xml";
        var configuration = new MybatisConfiguration();
        try (var xml = PostgresSchemaIT.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(xml);
            new XMLMapperBuilder(xml, configuration, resource, configuration.getSqlFragments()).parse();
        }
        try (var connection = connection("control");
                var session = new SqlSessionFactoryBuilder().build(configuration).openSession(connection)) {
            controlFixtures(connection);
            execute(connection, """
                    INSERT INTO dataset_versions(version_id,project_id,dataset_id,version)
                    VALUES ('later','p1','d','3')
                    """);
            publish(connection, "parent");
            DatasetMapper mapper = session.getMapper(DatasetMapper.class);
            mapper.insertFeedbackLineage("p1", new LineageEntity("edge", "p1", "parent", "child", "feedback@1", "eval-a"),
                    "[\"REFUSAL\"]");
            verifyFeedbackRetry(connection, mapper);
            mapper.insertFeedbackLineage("p1",
                    new LineageEntity("next-edge", "p1", "parent", "later", "feedback@1", "eval-b"),
                    "[\"FORMAT_ERROR\"]");
            mapper.insertFeedbackVersion("p1", "d", "later", "eval-b");
            assertEquals(0, mapper.advanceFeedbackBranch("p1", "d", "parent"));
            publish(connection, "later");
            assertEquals(1, mapper.advanceFeedbackBranch("p1", "d", "later"));
            publish(connection, "child");
            session.clearCache();
            assertEquals("PUBLISHED", mapper.feedbackProgress("p1", "eval-a", Map.of("example", ""))
                    .getFirst().getVersionStatus());
            assertEquals(0, mapper.advanceFeedbackBranch("p1", "d", "child"));
            try (var statement = connection.createStatement();
                    var row = statement.executeQuery("""
                            SELECT r.version_id,e.parent_version_id,e.operator_version,e.run_id,e.error_tags->>0
                            FROM dataset_refs r JOIN lineage_edges e ON e.child_version_id=r.version_id
                            WHERE r.project_id='p1' AND r.dataset_id='d' AND r.name='hardcases'
                            """)) {
                assertTrue(row.next());
                assertEquals("later", row.getString(1));
                assertEquals("parent", row.getString(2));
                assertEquals("feedback@1", row.getString(3));
                assertEquals("eval-b", row.getString(4));
                assertEquals("FORMAT_ERROR", row.getString(5));
            }
            rejected(connection, "UPDATE lineage_edges SET error_tags='[]' WHERE edge_id='edge'", "23514");
        }
    }

    /**
     * 验证未落样本的失败回流可见，新尝试覆盖旧收据，不能跨项目或跨源任务匹配。
     *
     * @param connection 本次事务。
     * @param mapper 实际数据集映射。
     * @throws SQLException 固件写入失败。
     */
    private void verifyFeedbackRetry(Connection connection, DatasetMapper mapper) throws SQLException {
        execute(connection, """
                INSERT INTO user_accounts(subject_id,username,display_name,email,password_hash)
                VALUES ('actor','actor','Actor','actor@example.test','fixture')
                """);
        execute(connection, """
                INSERT INTO quota_reservations(reservation_id,project_id,subject_id,request_key,
                    storage_bytes,tokens,month,permission)
                VALUES ('ra','p1','actor','a',1,0,'2026-12','DATASET_WRITE'),
                       ('rb','p1','actor','b',1,0,'2026-12','DATASET_WRITE')
                """);
        execute(connection, """
                INSERT INTO async_tasks(task_id,project_id,created_by,name,type,priority,status,idempotency_key,
                    request_hash,payload,quota_reservation_id,progress,error)
                VALUES ('ta','p1','actor','a','DATASET_IMPORT',0,'FAILED','a',repeat('a',64),'{}','ra',0,'IMPORT_FAILED'),
                       ('tb','p1','actor','b','DATASET_IMPORT',0,'SUCCEEDED','b',repeat('b',64),'{}','rb',100,NULL)
                """);
        execute(connection, """
                INSERT INTO dataset_versions(version_id,project_id,dataset_id,version,import_task_id)
                VALUES ('failed','p1','d','failed','ta')
                """);
        execute(connection, "UPDATE dataset_versions SET import_task_id='tb' WHERE version_id='child'");
        mapper.insertFeedbackVersion("p1", "d", "failed", "eval-a");
        mapper.insertFeedbackSamples("p1", "failed", List.of("example"));
        var lookup = Map.of("example", "");
        var failure = mapper.feedbackProgress("p1", "eval-a", lookup).getFirst();
        assertEquals("FAILED", failure.getImportStatus().name());
        assertEquals("IMPORT_FAILED", failure.getError());
        assertTrue(mapper.feedbackProgress("p2", "eval-a", lookup).isEmpty());
        assertTrue(mapper.feedbackProgress("p1", "eval-b", lookup).isEmpty());
        mapper.insertFeedbackVersion("p1", "d", "child", "eval-a");
        mapper.insertFeedbackSamples("p1", "child", List.of("example"));
        var retry = mapper.feedbackProgress("p1", "eval-a", Map.of("example", "failed")).getFirst();
        assertEquals("tb", retry.getImportTaskId());
        assertEquals("SUCCEEDED", retry.getImportStatus().name());
        assertEquals("DRAFT", retry.getVersionStatus());
    }

    /**
     * 验证加工任务可以更新进度，但不能改变输入快照或重复提交相同幂等键。
     *
     * @throws Exception JDBC 调用失败时由测试框架报告。
     */
    @Test
    void keepsPipelineSnapshotAndIdempotencyStable() throws Exception {
        try (var connection = connection("pipeline")) {
            execute(
                    connection,
                    """
                        INSERT INTO pipeline_definitions(pipeline_id,project_id,name,definition)
                        VALUES ('pipe','p1','Pipeline','{}')\
                        """);
            String values =
                    "'p1','pipe','actor','once','" + "a".repeat(64) + "','{}','[\"v1\"]','EVAL'";
            execute(
                    connection,
                    """
                        INSERT INTO pipeline_runs(run_id,project_id,pipeline_id,requested_by,
                        idempotency_key,request_hash,definition_snapshot,input_version_ids,
                        split)
                        VALUES ('run',\
                        """
                            + values
                            + ")");
            execute(
                    connection,
                    "UPDATE pipeline_runs SET progress=50,status='RUNNING' WHERE run_id='run'");
            rejected(
                    connection,
                    """
                        UPDATE pipeline_runs
                        SET definition_snapshot='{\"changed\":true}'
                        WHERE run_id='run'\
                        """,
                    "23514");
            rejected(
                    connection,
                    """
                        INSERT INTO pipeline_runs(run_id,project_id,pipeline_id,requested_by,
                        idempotency_key,request_hash,definition_snapshot,input_version_ids,
                        split)
                        VALUES ('duplicate',\
                        """
                            + values
                            + ")",
                    "23505");
            rejected(
                    connection,
                    "UPDATE pipeline_runs SET progress=101 WHERE run_id='run'",
                    "23514");
        }
    }

    /**
     * 验证套件拒绝训练分区、空指标和跨项目任务，生成后保持不可变。
     *
     * @throws Exception JDBC 调用失败时由测试框架报告。
     */
    @Test
    void keepsEvaluationSuitesImmutableAndProjectScoped() throws Exception {
        try (var connection = connection("eval")) {
            evalFixture(connection);
            rejected(
                    connection,
                    "UPDATE eval_suites SET name='changed' WHERE suite_id='suite'",
                    "23514");
            rejected(connection, "DELETE FROM eval_suites WHERE suite_id='suite'", "23514");
            rejected(
                    connection,
                    """
                        INSERT INTO eval_suites(suite_id,project_id,name,dataset_id,dataset_version_id,
                        split,evaluator_snapshot)
                        VALUES ('train','p1','bad','d','v','TRAIN','[{}]')\
                        """,
                    "23514");
            rejected(
                    connection,
                    """
                        INSERT INTO eval_suites(suite_id,project_id,name,dataset_id,dataset_version_id,
                        split,evaluator_snapshot)
                        VALUES ('empty','p1','bad','d','v','EVAL','[]')\
                        """,
                    "23514");
            rejected(
                    connection,
                    """
                        INSERT INTO eval_tasks(task_id,project_id,suite_id,name,requested_by,
                        idempotency_key,request_hash)
                        VALUES ('cross','p2','suite','bad','actor','once','\
                        """
                            + "a".repeat(64)
                            + "')",
                    "23503");
        }
    }

    /**
     * 验证门禁基线必须与策略属于同一套件，审计结果生成后不能篡改。
     *
     * @throws Exception JDBC 调用失败时由测试框架报告。
     */
    @Test
    void preservesGateSuiteConsistencyAndAudit() throws Exception {
        try (var connection = connection("eval")) {
            evalFixture(connection);
            execute(
                    connection,
                    """
                        INSERT INTO eval_tasks(task_id,project_id,suite_id,name,requested_by,
                        idempotency_key,request_hash)
                        VALUES ('task','p1','suite','Eval','actor','task-once','\
                        """
                            + "a".repeat(64)
                            + "')");
            execute(
                    connection,
                    """
                        INSERT INTO gate_policies(policy_id,project_id,suite_id,name,baseline_task_id,
                        rules)
                        VALUES ('policy','p1','suite','Gate','task','[{}]')\
                        """);
            execute(
                    connection,
                    """
                        INSERT INTO gate_executions(execution_id,project_id,policy_id,task_id,
                        suite_id,requested_by,idempotency_key,request_hash,status,policy_snapshot,
                        reasons,rule_results)
                        VALUES ('gate','p1','policy','task','suite','actor','once','\
                        """
                            + "a".repeat(64)
                            + "','PASS','{}','[]','[]')");
            rejected(
                    connection,
                    "UPDATE gate_executions SET status='FAIL' WHERE execution_id='gate'",
                    "23514");
            rejected(
                    connection,
                    "UPDATE eval_tasks SET config_snapshot='{\"changed\":true}' WHERE"
                            + " task_id='task'",
                    "23514");
            execute(
                    connection,
                    """
                        INSERT INTO eval_suites(suite_id,project_id,name,dataset_id,dataset_version_id,
                        split,evaluator_snapshot)
                        VALUES ('other','p1','Other','d','v','EVAL','[{}]')\
                        """);
            rejected(
                    connection,
                    """
                        INSERT INTO gate_policies(policy_id,project_id,suite_id,name,baseline_task_id,
                        rules)
                        VALUES ('bad','p1','other','bad','task','[{}]')\
                        """,
                    "23503");
        }
    }

    /**
     * 每个分片都通过时绑定最终内容摘要，单次缺证据使整份输出失去自动复核资格。
     *
     * @throws Exception PostgreSQL 或 Mapper 验证失败。
     */
    @Test
    void bindsOnlyFullyVerifiedOutputToFinalVersionHash() throws Exception {
        var configuration = new MybatisConfiguration();
        var path = "mapper/dataset/DatasetMapper.xml";
        try (var xml = getClass().getClassLoader().getResourceAsStream(path)) {
            new XMLMapperBuilder(xml, configuration, path, configuration.getSqlFragments()).parse();
        }
        try (var connection = connection("control");
                var session = new SqlSessionFactoryBuilder().build(configuration).openSession(connection)) {
            controlFixtures(connection);
            var datasets = session.getMapper(DatasetMapper.class);
            var hash = "a".repeat(64);
            var operator = "hub.privacy.redact";

            datasets.appendPrivacyEvidence("p1", "parent", operator, "1", "task", true, 1);
            datasets.appendPrivacyEvidence("p1", "parent", operator, "1", "task", true, 2);
            assertNull(datasets.version("p1", "d", "parent", false).orElseThrow().getPrivacyEvidenceKind());
            datasets.imported("p1", "parent", hash, "s3://private/manifest", true);
            var parent = DatasetConverter.row(datasets.version("p1", "d", "parent", false).orElseThrow()).getView();
            assertEquals(hash, parent.getPrivacyEvidence().getContentHash());
            assertEquals(3L, parent.getPrivacyEvidence().getRedactedCount());
            datasets.reviewStatuses("p1", "parent", "PASSED", "PASSED", "OPERATOR_REDACTION", null, null, "核验通过");
            assertEquals(1, datasets.publish("p1", "parent", hash));

            datasets.appendPrivacyEvidence("p1", "child", operator, "1", "task", false, 0);
            datasets.appendPrivacyEvidence("p1", "child", operator, "1", "task", true, 2);
            datasets.imported("p1", "child", hash, "s3://private/manifest", true);
            var child = DatasetConverter.row(datasets.version("p1", "d", "child", false).orElseThrow()).getView();
            assertNull(child.getPrivacyEvidence());
        }
    }

    /**
     * 创建后续约束测试需要的草稿版本，测试数据全部在事务结束时回滚。
     *
     * @param connection 当前测试事务。
     * @throws SQLException 测试前置数据创建失败时抛出。
     */
    private static void controlFixtures(Connection connection) throws SQLException {
        execute(connection, "INSERT INTO projects(project_id,name) VALUES ('p1','Project')");
        execute(
                connection,
                """
                    INSERT INTO datasets(dataset_id,project_id,name,modality)
                    VALUES ('d','p1','Dataset','TEXT')\
                    """);
        execute(
                connection,
                """
                    INSERT INTO dataset_versions(version_id,project_id,dataset_id,version)
                    VALUES ('parent','p1','d','1'),('child','p1','d','2')\
                    """);
    }

    /**
     * 使用完整字段发布一个测试版本。
     *
     * @param connection 当前测试事务。
     * @param versionId 测试创建的固定版本标识。
     * @throws SQLException 发布操作失败时抛出。
     */
    private static void publish(Connection connection, String versionId) throws SQLException {
        try (var statement =
                connection.prepareStatement(
                        """
                            UPDATE dataset_versions
                            SET status='PUBLISHED',content_hash=?,storage_uri='s3://hub/data',
                            published_at=now(),privacy_status='PASSED',leakage_status='PASSED',
                            import_complete=true,privacy_evidence_kind='MANUAL_ATTESTATION',
                            privacy_evidence_reason='测试夹具人工确认无敏感字段',
                            privacy_attested_by='actor',privacy_attested_at=now()
                            WHERE version_id=?\
                            """)) {
            statement.setString(1, "a".repeat(64));
            statement.setString(2, versionId);
            assertEquals(1, statement.executeUpdate());
        }
    }

    /**
     * 创建用于任务和门禁测试的不可变套件。
     *
     * @param connection 当前测试事务。
     * @throws SQLException 测试前置数据创建失败时抛出。
     */
    private static void evalFixture(Connection connection) throws SQLException {
        execute(
                connection,
                """
                    INSERT INTO eval_suites(suite_id,project_id,name,dataset_id,dataset_version_id,
                    split,evaluator_snapshot)
                    VALUES ('suite','p1','Suite','d','v','EVAL','[{}]')\
                    """);
    }

    /**
     * 打开仅使用临时 Schema 的事务连接，关闭连接时未提交数据自动回滚。
     *
     * @param service 需要验证的服务标识。
     * @return 已选择临时 Schema 的 JDBC 连接。
     * @throws SQLException 数据库连接失败时抛出。
     */
    private static Connection connection(String service) throws SQLException {
        var connection = DriverManager.getConnection(jdbcUrl, username, password);
        connection.setSchema(SCHEMAS.get(service));
        connection.setAutoCommit(false);

        return connection;
    }

    /**
     * 执行不包含外部输入的固定测试 SQL。
     *
     * @param connection 当前测试事务。
     * @param sql 测试内部的固定 SQL。
     * @throws SQLException SQL 执行失败时抛出。
     */
    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * 验证约束错误，并回滚到保存点以继续验证当前事务的其他边界。
     *
     * @param connection 当前测试事务。
     * @param sql 预期被拒绝的固定 SQL。
     * @param sqlState PostgreSQL 应返回的标准错误码。
     * @throws SQLException 创建或回滚保存点失败时抛出。
     */
    private static void rejected(
            Connection connection,
            String sql,
            String sqlState)
            throws SQLException {
        var savepoint = connection.setSavepoint();
        var error = assertThrows(SQLException.class, () -> execute(connection, sql));
        assertEquals(sqlState, error.getSQLState());
        connection.rollback(savepoint);
    }

    /**
     * 只删除本次测试创建并登记的随机 Schema，禁止使用业务 Schema 名称。
     *
     * @throws SQLException 临时 Schema 清理失败时抛出。
     */
    @AfterAll
    static void dropSchemas() throws SQLException {
        if (SCHEMAS.isEmpty()) {
            return;
        }

        try (var connection = DriverManager.getConnection(jdbcUrl, username, password);
                var statement = connection.createStatement()) {
            for (String schema : SCHEMAS.values()) {
                assertTrue(schema.matches("it_hub_(control|pipeline|eval)_[a-f0-9]{32}"));
                statement.execute("DROP SCHEMA \"" + schema + "\" CASCADE");
            }
        }
    }
}
