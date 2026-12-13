package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hub.core.bo.dataset.DatasetShard;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** 合成一次加工和一次已结算评测，只在各自的独立演练库中构造和核对数据。 */
final class RecoveryFixture {

    /** 禁止实例化。 */
    private RecoveryFixture() {}

    /**
     * 生成两个草稿，先登记血缘，再由调用方分别绑定分片并发布。
     *
     * @param control 控制面源库。
     * @param pipeline 加工源库。
     * @param evaluation 评测源库。
     */
    static void seed(JdbcTemplate control, JdbcTemplate pipeline, JdbcTemplate evaluation) {
        control.execute("""
                INSERT INTO projects(project_id, name) VALUES ('dr', 'dr');
                INSERT INTO datasets(project_id, dataset_id, name, modality) VALUES ('dr', 'data', 'data', 'TEXT');
                INSERT INTO dataset_versions(project_id, dataset_id, version_id, version)
                    VALUES ('dr', 'data', 'v1', '1'), ('dr', 'data', 'v2', '2');
                INSERT INTO lineage_edges(edge_id, project_id, parent_version_id, child_version_id, operator_version, run_id)
                    VALUES ('edge', 'dr', 'v1', 'v2', 'clean-v1', 'run');
                INSERT INTO user_accounts(subject_id, username, display_name, email, password_hash, enabled)
                    VALUES ('tester', 'tester', 'tester', 'test@example.invalid', 'disabled', false);
                INSERT INTO project_monthly_usage(project_id, month, tokens_used) VALUES ('dr', '2026-12', 12);
                INSERT INTO quota_reservations(reservation_id, project_id, subject_id, request_key, storage_bytes,
                    tokens, month, permission, settled, actual_storage_bytes, actual_tokens)
                    VALUES ('budget', 'dr', 'tester', 'eval', 0, 16, '2026-12', 'EVAL_WRITE', true, 0, 12);
                INSERT INTO async_tasks(task_id, project_id, created_by, name, type, priority, status, idempotency_key,
                    request_hash, payload, quota_reservation_id, progress, actual_tokens)
                    VALUES ('eval', 'dr', 'tester', 'eval', 'EVALUATION', 1, 'SUCCEEDED', 'eval', repeat('a',64),
                        '{"kind":"sut-inference-v1","datasetVersionId":"v2"}', 'budget', 100, 12);
                INSERT INTO project_audit_events(event_id, project_id, subject_id, action, resource_id)
                    VALUES ('audit', 'dr', 'tester', 'TASK_SUCCEEDED', 'eval');
                """);
        pipeline.execute("""
                INSERT INTO pipeline_definitions(pipeline_id, project_id, name, definition)
                    VALUES ('clean', 'dr', 'clean', '{}');
                INSERT INTO pipeline_runs(run_id, project_id, pipeline_id, requested_by, idempotency_key,
                    request_hash, definition_snapshot, input_version_ids, split, status, progress, output_version_id)
                    VALUES ('run', 'dr', 'clean', 'tester', 'clean', repeat('b',64), '{}', '["v1"]', 'EVAL', 'SUCCEEDED', 100, 'v2');
                """);
        evaluation.execute("""
                INSERT INTO inference_run_epochs(project_id, task_id, attempt) VALUES ('dr', 'eval', 2);
                INSERT INTO inference_sample_checkpoints(project_id, task_id, sample_id, revision, succeeded,
                    billed_tokens, result_json, published_revision)
                    VALUES ('dr', 'eval', 's1', 2, true, 12, '{}', 2);
                """);
    }

    /**
     * 在冻结前写入目录，恢复后不更新已发布对象的版本号。
     *
     * @param db 控制面源库。
     * @param version 版本标识。
     * @param shard 已写入的真实分片。
     * @param fingerprint 样本指纹。
     * @param content 目录摘要。
     * @param uri 清单地址。
     */
    static void publish(JdbcTemplate db, String version, DatasetShard shard, String fingerprint, String content, String uri) {
        db.update("""
                INSERT INTO dataset_shards(project_id,version_id,shard_index,object_key,object_version_id,sample_count,storage_bytes)
                    VALUES ('dr', ?, 0, ?, ?, 1, ?)
                """, version, shard.getObjectKey(), shard.getObjectVersionId(), shard.getStorageBytes());
        db.update("""
                INSERT INTO dataset_sample_index(project_id,version_id,sample_id,ordinal,split,content_hash,shard_index,row_index)
                    VALUES ('dr', ?, 's1', 0, 'EVAL', ?, 0, 0)
                """, version, fingerprint);
        assertEquals(1, db.update("""
                UPDATE dataset_versions SET status='PUBLISHED', content_hash=?, storage_uri=?, sample_count=1,
                    eval_count=1, import_complete=true, published_at=now(), privacy_status='PASSED', leakage_status='PASSED',
                    privacy_evidence_kind='MANUAL_ATTESTATION', privacy_attested_by='tester', privacy_attested_at=now(),
                    privacy_evidence_reason='synthetic drill'
                WHERE project_id='dr' AND version_id=?
                """, content, uri, version));
    }

    /**
     * 从恢复后的控制面读取清单、精确对象版本、目录和样本指纹。
     *
     * @param control 恢复后的控制面库。
     * @param version 指定版本。
     * @return 唯一分片的核对字段。
     */
    static Map<String, Object> snapshot(JdbcTemplate control, String version) {
        return control.queryForMap("""
                SELECT v.storage_uri, v.content_hash AS digest, s.object_key, s.object_version_id, s.storage_bytes,
                       i.content_hash AS fingerprint
                FROM dataset_versions v JOIN dataset_shards s USING(project_id,version_id)
                JOIN dataset_sample_index i USING(project_id,version_id,shard_index)
                WHERE v.project_id='dr' AND v.dataset_id='data' AND v.version_id=? AND v.status='PUBLISHED'
                  AND v.sample_count=1 AND v.eval_count=1 AND s.sample_count=1 AND s.shard_index=0
                  AND i.sample_id='s1' AND i.split='EVAL' AND i.row_index=0 AND i.ordinal=0
                """, version);
    }

    /**
     * 分服务核对运行血缘、审计、结算和投递水位，检查额外或缺失的样本。
     *
     * @param control 控制面恢复库。
     * @param pipeline 加工恢复库。
     * @param evaluation 评测恢复库。
     */
    static void verify(JdbcTemplate control, JdbcTemplate pipeline, JdbcTemplate evaluation) {
        var run = control.queryForObject("""
                SELECT run_id FROM lineage_edges WHERE project_id='dr' AND edge_id='edge'
                    AND parent_version_id='v1' AND child_version_id='v2' AND operator_version='clean-v1'
                """, String.class);
        assertEquals("run", run);
        assertEquals("v2", pipeline.queryForObject("""
                SELECT output_version_id FROM pipeline_runs WHERE project_id='dr' AND run_id=?
                    AND input_version_ids='["v1"]' AND status='SUCCEEDED' AND split='EVAL'
                """, String.class, run));
        assertEquals(2, control.queryForObject("SELECT count(*) FROM dataset_sample_index", Integer.class));
        assertEquals(1, evaluation.queryForObject("SELECT count(*) FROM inference_sample_checkpoints", Integer.class));
        var tokens = evaluation.queryForObject("""
                SELECT billed_tokens FROM inference_sample_checkpoints JOIN inference_run_epochs USING(project_id,task_id)
                WHERE project_id='dr' AND task_id='eval' AND sample_id='s1' AND succeeded
                  AND attempt=2 AND revision=2 AND published_revision=revision
                """, Long.class);
        assertEquals(12L, tokens);
        assertEquals(tokens, control.queryForObject("""
                SELECT u.tokens_used FROM projects p JOIN async_tasks t USING(project_id)
                JOIN quota_reservations q ON q.project_id=p.project_id AND q.reservation_id=t.quota_reservation_id
                JOIN project_monthly_usage u ON u.project_id=p.project_id AND u.month=q.month
                JOIN project_audit_events a ON a.project_id=p.project_id AND a.resource_id=t.task_id
                WHERE p.project_id='dr' AND t.task_id='eval' AND t.status='SUCCEEDED' AND t.payload->>'datasetVersionId'='v2'
                  AND a.event_id='audit' AND a.action='TASK_SUCCEEDED' AND a.subject_id=t.created_by
                  AND q.subject_id=t.created_by AND q.settled AND q.month='2026-12' AND q.tokens=16
                  AND t.actual_tokens=q.actual_tokens AND q.actual_tokens=u.tokens_used
                """, Long.class));
    }
}
