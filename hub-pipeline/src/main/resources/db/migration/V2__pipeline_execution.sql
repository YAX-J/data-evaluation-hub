-- 本迁移只扩展加工服务自有表；原 V1 与控制面迁移保持原样。
ALTER TABLE pipeline_runs ADD COLUMN task_id varchar(128);
ALTER TABLE pipeline_runs ADD COLUMN request_payload jsonb NOT NULL DEFAULT '{}'::jsonb;
ALTER TABLE pipeline_runs ADD COLUMN owner_attempt integer NOT NULL DEFAULT 0 CHECK (owner_attempt >= 0);
CREATE INDEX pipeline_runs_reconcile_idx ON pipeline_runs(created_at,run_id) WHERE status IN ('QUEUED','RUNNING') AND task_id IS NOT NULL;
CREATE UNIQUE INDEX pipeline_runs_task_idx ON pipeline_runs(project_id,task_id) WHERE task_id IS NOT NULL;

-- 检查点与实际分片目录在同一加工服务事务中提交，节点重领跳过已经完成的批次。
ALTER TABLE pipeline_runs ADD CONSTRAINT pipeline_runs_project_run_unique UNIQUE (project_id,run_id);
CREATE TABLE pipeline_node_shards (
    project_id varchar(128) NOT NULL,
    run_id varchar(128) NOT NULL,
    node_id varchar(128) NOT NULL,
    shard_index integer NOT NULL CHECK (shard_index>=0),
    object_key text NOT NULL,
    object_version_id text NOT NULL,
    sample_count integer NOT NULL CHECK (sample_count BETWEEN 0 AND 1000),
    storage_bytes bigint NOT NULL CHECK (storage_bytes>=0),
    PRIMARY KEY(project_id,run_id,node_id,shard_index),
    FOREIGN KEY(project_id,run_id) REFERENCES pipeline_runs(project_id,run_id)
);

CREATE FUNCTION protect_pipeline_submission_binding() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.request_payload IS DISTINCT FROM OLD.request_payload OR
       (OLD.task_id IS NOT NULL AND NEW.task_id IS DISTINCT FROM OLD.task_id) THEN
        RAISE EXCEPTION 'Pipeline submission binding is immutable' USING ERRCODE = '23514';
    END IF;
    IF NEW.owner_attempt < OLD.owner_attempt THEN
        RAISE EXCEPTION 'Pipeline execution attempt cannot regress' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER pipeline_submission_binding_protected BEFORE UPDATE ON pipeline_runs
    FOR EACH ROW EXECUTE FUNCTION protect_pipeline_submission_binding();

-- 汇合分支仅合并相同身份且内容相同的样本；相同身份但内容不同必须显式失败。
CREATE TABLE pipeline_node_samples (
    project_id varchar(128) NOT NULL,
    run_id varchar(128) NOT NULL,
    node_id varchar(128) NOT NULL,
    phase varchar(8) NOT NULL CHECK (phase IN ('INPUT','OUTPUT')),
    sample_id varchar(128) NOT NULL,
    content_hash char(64) NOT NULL,
    PRIMARY KEY(project_id,run_id,node_id,phase,sample_id),
    FOREIGN KEY(project_id,run_id) REFERENCES pipeline_runs(project_id,run_id)
);
