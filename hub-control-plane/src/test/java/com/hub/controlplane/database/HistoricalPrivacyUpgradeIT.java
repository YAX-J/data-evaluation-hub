package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.hub.controlplane.config.LeakageProperties;
import com.hub.controlplane.config.TaskExecutionProperties;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.dataset.DatasetGovernanceMapper;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.dataset.LeakageMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.project.QuotaMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.impl.dataset.DatasetGovernanceServiceImpl;
import com.hub.controlplane.service.impl.dataset.DatasetServiceImpl;
import com.hub.controlplane.service.impl.dataset.LeakageScanServiceImpl;
import com.hub.controlplane.service.impl.project.QuotaServiceImpl;
import com.hub.controlplane.service.impl.task.TaskServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.InferenceTasks;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.dataset.DatasetReferenceRequest;
import com.hub.core.dto.dataset.HistoricalPrivacyAttestationRequest;
import com.hub.core.dto.sut.InferenceRunRequest;
import com.hub.core.dto.sut.InferenceSubmission;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PrivacyEvidenceKind;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/** 在真实 PostgreSQL 中验证历史快照升级、追加确认及原套件重新发起推理。 */
class HistoricalPrivacyUpgradeIT {

    /**
     * V7 发布快照升级后先拒绝发起推理，管理员补录后可继续使用原版本和真实任务队列。
     *
     * @throws Exception 数据库、迁移或 Mapper 失败。
     */
    @Test
    void restoresPreviouslyBoundSuiteWithoutMutatingPublishedVersion() throws Exception {
        var url = System.getenv("HUB_IT_PG_URL");
        var username = System.getenv("HUB_IT_PG_USERNAME");
        var password = System.getenv("HUB_IT_PG_PASSWORD");
        var schema = "it_hub_privacy_" + UUID.randomUUID().toString().replace("-", "");
        var evalSchema = schema + "_eval";
        try (var connection = DriverManager.getConnection(url, username, password);
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
            try {
                statement.execute("CREATE SCHEMA " + evalSchema);
                var flyway = Flyway.configure().dataSource(url, username, password)
                        .defaultSchema(schema).schemas(schema).createSchemas(false).cleanDisabled(true);
                assertEquals(7, flyway.target("7").load().migrate().migrationsExecuted);
                connection.setSchema(schema);
                createV7History(connection);
                assertEquals(1, flyway.target("8").load().migrate().migrationsExecuted);
                try (var legacy = connection.createStatement()) {
                    legacy.execute("""
                            INSERT INTO dataset_versions(project_id,dataset_id,version_id,version,status,content_hash,
                                storage_uri,import_complete,privacy_status,leakage_status,published_at,
                                privacy_evidence_kind,privacy_evidence_operator,privacy_evidence_operator_version,
                                privacy_redacted_count,privacy_evidence_task_id)
                            VALUES ('p','d','v8','v8-auto','PUBLISHED',repeat('e',64),'s3://private/old',true,
                                'PASSED','PASSED',now(),'OPERATOR_REDACTION','hub.privacy.redact','1',0,'old-run')
                            """);
                }
                var run = publishedSuite(connection, url, username, password, evalSchema);
                assertEquals(4, flyway.target("12").load().migrate().migrationsExecuted);
                try (var verification = DriverManager.getConnection(url, username, password)) {
                    verification.setSchema(schema);
                    verification.setAutoCommit(false);
                    verifyRecovery(verification, run);
                }
            } finally {
                statement.execute("DROP SCHEMA IF EXISTS " + evalSchema + " CASCADE");
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    /**
     * 在独立评测 Schema 中登记与 V7 输入绑定的不可变套件，模拟评测引擎按父级运行下发原绑定。
     *
     * @param connection 本地隔离测试数据库连接。
     * @param url 连接地址。
     * @param username 专用账号。
     * @param password 测试库凭证。
     * @param schema 评测 Schema。
     * @return 原套件发起的固定推理请求。
     * @throws SQLException 套件夹具写入失败。
     */
    private InferenceSubmission publishedSuite(
            Connection connection, String url, String username, String password, String schema) throws SQLException {
        var location = Path.of(System.getProperty("hub.repo-root", "..")).toAbsolutePath().normalize()
                .resolve("hub-eval-engine/src/main/resources/db/migration");
        Flyway.configure().dataSource(url, username, password).defaultSchema(schema).schemas(schema)
                .createSchemas(false).locations("filesystem:" + location).load().migrate();
        connection.setSchema(schema);
        try (var sql = connection.createStatement()) {
            sql.execute("""
                    INSERT INTO eval_suites(suite_id,project_id,name,dataset_id,dataset_version_id,split,evaluator_snapshot)
                    VALUES ('v7-suite','p','历史套件','d','v','EVAL','[{}]')
                    """);
            try (var suite = sql.executeQuery("SELECT * FROM eval_suites WHERE suite_id='v7-suite'")) {
                assertTrue(suite.next());
                var run = new InferenceRunRequest();
                run.setName("旧套件重新评测");
                run.setTargetId("sut");
                run.setDatasetId(suite.getString("dataset_id"));
                run.setDatasetVersionId(suite.getString("dataset_version_id"));
                return new InferenceSubmission(run, null, "d".repeat(64), suite.getString("suite_id"), "parent", 100);
            }
        }
    }

    /**
     * 在 V7 建立真实样本目录、无训练基线的成功扫描及已发布版本。
     *
     * @param connection 当前专用 Schema。
     * @throws SQLException 夹具写入失败。
     */
    private void createV7History(Connection connection) throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute("""
                    INSERT INTO projects(project_id,name) VALUES ('p','历史项目'), ('reader','消费项目');
                    INSERT INTO user_accounts(subject_id,username,display_name,email,password_hash)
                    VALUES ('admin','admin','管理员','admin@example.test','fixture'),
                           ('evaluator','evaluator','评测员','eval@example.test','fixture');
                    INSERT INTO project_members(project_id,subject_id,role)
                    VALUES ('p','admin','PROJECT_ADMIN'), ('p','evaluator','EVALUATOR'),
                           ('reader','evaluator','DEVELOPER');
                    INSERT INTO datasets(dataset_id,project_id,name,modality) VALUES ('d','p','历史资产','TEXT');
                    INSERT INTO dataset_versions(project_id,dataset_id,version_id,version,content_hash,import_complete,
                        storage_uri,sample_count,eval_count)
                    VALUES ('p','d','v','v7',repeat('a',64),true,'s3://private/old-manifest',1,1);
                    INSERT INTO dataset_shards(project_id,version_id,shard_index,object_key,object_version_id,
                        sample_count,storage_bytes) VALUES ('p','v',0,'old-shard','old-object-version',1,100);
                    INSERT INTO dataset_sample_index(project_id,version_id,sample_id,ordinal,split,content_hash,
                        shard_index,row_index) VALUES ('p','v','sample',0,'EVAL',repeat('b',64),0,0);
                    INSERT INTO quota_reservations(reservation_id,project_id,subject_id,request_key,storage_bytes,
                        tokens,month,permission) VALUES ('q','p','admin','historical-scan',0,0,'2026-12','DATASET_WRITE');
                    INSERT INTO async_tasks(task_id,project_id,created_by,name,type,priority,status,idempotency_key,
                        request_hash,payload,quota_reservation_id,progress)
                    VALUES ('scan','p','admin','旧扫描','LEAKAGE_SCAN',50,'SUCCEEDED','scan',repeat('c',64),'{}','q',100);
                    INSERT INTO dataset_leakage_scans(project_id,task_id,version_id,candidate_hash,baseline_fingerprint,
                        ngram_size,similarity_threshold,max_pollution_rate,candidate_count,scanned_count,status,completed_at)
                    VALUES ('p','scan','v',repeat('a',64),
                        'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855',
                        3,0.8,0,1,1,'PASSED',now());
                    UPDATE dataset_versions SET status='PUBLISHED',published_at=now(),privacy_status='PASSED',
                        leakage_status='PASSED',leakage_scan_task_id='scan' WHERE version_id='v';
                    UPDATE datasets SET visibility='SHARED',privacy_status='PASSED',sharing_approved=true WHERE dataset_id='d';
                    INSERT INTO dataset_sharing_requests(request_id,project_id,dataset_id,version_id,target_visibility,
                        expected_visibility,status,requested_by,reason,decision_by,decision_reason,decided_at)
                    VALUES ('share','p','d','v','SHARED','PRIVATE','APPROVED','admin','历史共享','admin','已审核',now());
                    INSERT INTO dataset_shared_versions(project_id,dataset_id,version_id,request_id)
                    VALUES ('p','d','v','share');
                    """);
        }
    }

    /**
     * 用生产 Mapper 和任务服务核对补录权限、带套件发起推理及已发布快照未被更新。
     *
     * @param connection 升级后 Schema 的独立事务。
     * @param submission 评测服务已有套件的原始绑定。
     * @throws Exception Mapper 装载或数据库断言失败。
     */
    private void verifyRecovery(Connection connection, InferenceSubmission submission) throws Exception {
        var configuration = new MybatisConfiguration();
        for (var resource : List.of("dataset/DatasetMapper", "dataset/LeakageMapper", "dataset/DatasetGovernanceMapper",
                "project/ProjectMapper", "project/QuotaMapper", "auth/UserAccountMapper", "task/TaskMapper")) {
            var path = "mapper/" + resource + ".xml";
            try (var xml = getClass().getClassLoader().getResourceAsStream(path)) {
                new XMLMapperBuilder(xml, configuration, path, configuration.getSqlFragments()).parse();
            }
        }
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(connection)) {
            var datasets = session.getMapper(DatasetMapper.class);
            var projects = session.getMapper(ProjectMapper.class);
            var taskRows = session.getMapper(TaskMapper.class);
            var accounts = mock(AccountService.class);
            var access = new ProjectAccessService(projects, accounts);
            var clock = Clock.systemUTC();
            var quotas = new QuotaServiceImpl(access, accounts, session.getMapper(QuotaMapper.class), projects, clock);
            var tasks = new TaskServiceImpl(taskRows, access, accounts, projects,
                    session.getMapper(UserAccountMapper.class), quotas, clock, new TaskExecutionProperties());
            var leakage = new LeakageScanServiceImpl(access, accounts, datasets, session.getMapper(LeakageMapper.class),
                    taskRows, tasks, projects, new LeakageProperties());
            var governance = new DatasetGovernanceServiceImpl(access, accounts, datasets,
                    session.getMapper(DatasetGovernanceMapper.class), null, leakage, projects, null);
            var service = new DatasetServiceImpl(access, datasets, projects, accounts, taskRows, null, null, null, leakage);
            var inference = new InferenceTasks(access, tasks, governance, null, null, projects, null, null);
            var attestation = new HistoricalPrivacyAttestationRequest();
            attestation.setNoSensitiveFieldsConfirmed(true);
            attestation.setReason("核对原始发布版本无敏感字段");
            var reference = new DatasetReferenceRequest();
            reference.setSourceProjectId("p");
            reference.setSourceDatasetId("d");
            reference.setSourceVersionId("v");

            when(accounts.current()).thenReturn(UserAccount.builder().id("evaluator").build());
            assertEquals(0L, governance.catalog("reader", "", 1, 10).getTotal());
            var blocked = assertThrows(HubException.class, () -> inference.submit("p", "retry", submission));
            assertEquals(ErrorCode.PRIVACY_EVIDENCE_REQUIRED, blocked.getErrorCode());
            assertTrue(blocked.getMessage().contains("补录"));
            assertEquals(ErrorCode.PRIVACY_EVIDENCE_REQUIRED, assertThrows(HubException.class,
                    () -> governance.reference("reader", "historical", reference)).getErrorCode());
            assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                    () -> service.attestHistoricalPrivacy("p", "d", "v", attestation)).getErrorCode());

            when(accounts.current()).thenReturn(UserAccount.builder().id("admin").build());
            assertNull(service.version("p", "d", "v8").getPrivacyEvidence());
            var upgradedLegacy = service.attestHistoricalPrivacy("p", "d", "v8", attestation);
            assertEquals(PrivacyEvidenceKind.MANUAL_ATTESTATION, upgradedLegacy.getPrivacyEvidence().getKind());
            assertEquals("e".repeat(64), upgradedLegacy.getContentHash());
            assertEquals("OPERATOR_REDACTION", datasets.version("p", "d", "v8", false)
                    .orElseThrow().getPrivacyEvidenceKind());
            var restored = service.attestHistoricalPrivacy("p", "d", "v", attestation);
            assertEquals(PrivacyEvidenceKind.MANUAL_ATTESTATION, restored.getPrivacyEvidence().getKind());
            assertEquals("admin", restored.getPrivacyEvidence().getAttestedBy());
            assertEquals("a".repeat(64), restored.getContentHash());

            when(accounts.current()).thenReturn(UserAccount.builder().id("evaluator").build());
            var catalog = governance.catalog("reader", "", 1, 10);
            assertEquals(1L, catalog.getTotal());
            assertEquals("v", catalog.getItems().getFirst().getVersionId());
            var restoredReference = governance.reference("reader", "historical", reference);
            assertEquals("v", restoredReference.getSourceVersionId());
            assertEquals("v", governance.referenced("reader", restoredReference.getId()).getVersionId());
            var queued = inference.submit("p", "retry", submission);
            assertEquals(TaskStatus.QUEUED, queued.getStatus());
            var states = taskRows.inferenceStates("p", List.of(queued.getId(), "scan"));
            assertEquals(1, states.size());
            assertEquals(queued.getId(), states.getFirst().getId());
            assertTrue(taskRows.inferenceStates("reader", List.of(queued.getId())).isEmpty());
            var recovery = taskRows.evaluationChildren("p", List.of("parent"));
            assertEquals(1, recovery.size());
            assertEquals("sut", recovery.getFirst().getTargetId());
            assertEquals("evaluator", recovery.getFirst().getSubject());
            assertEquals("retry", recovery.getFirst().getRequestKey());
            assertTrue(taskRows.evaluationChildren("reader", List.of("parent")).isEmpty());
            assertEquals(1L, taskRows.runningCount("p"));
            assertNull(datasets.version("p", "d", "v", false).orElseThrow().getPrivacyEvidenceKind());
            try (var sql = connection.createStatement();
                    var result = sql.executeQuery("SELECT content_hash FROM dataset_sample_index WHERE version_id='v'")) {
                assertTrue(result.next());
                assertEquals("b".repeat(64), result.getString(1));
            }
            assertEquals("DATASET_HISTORICAL_PRIVACY_ATTESTED", projects.audits("p", 10, 0L).stream()
                    .filter(event -> event.getResourceId().equals("v")).findFirst().orElseThrow().getAction());
        }
    }
}
