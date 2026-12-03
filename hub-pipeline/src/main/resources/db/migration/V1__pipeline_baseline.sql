-- 加工服务独立拥有流水线定义和运行状态，不引用其他服务的数据库表。
CREATE TABLE pipeline_definitions (
    pipeline_id varchar(128) PRIMARY KEY CHECK (btrim(pipeline_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    description text NOT NULL DEFAULT '',
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, pipeline_id)
);
CREATE INDEX pipeline_definitions_project_idx ON pipeline_definitions(project_id, updated_at DESC, pipeline_id);
COMMENT ON TABLE pipeline_definitions IS '流水线可编辑定义，执行时另行保存定义快照';

CREATE TABLE pipeline_runs (
    run_id varchar(128) PRIMARY KEY CHECK (btrim(run_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    pipeline_id varchar(128) NOT NULL,
    requested_by varchar(128) NOT NULL CHECK (btrim(requested_by) <> ''),
    idempotency_key varchar(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    definition_snapshot jsonb NOT NULL CHECK (jsonb_typeof(definition_snapshot) = 'object'),
    input_version_ids jsonb NOT NULL CHECK (jsonb_typeof(input_version_ids) = 'array'),
    split varchar(8) NOT NULL CHECK (split IN ('TRAIN', 'EVAL', 'GOLD')),
    status varchar(16) NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    progress numeric(5,2) NOT NULL DEFAULT 0 CHECK (progress BETWEEN 0 AND 100),
    output_version_id varchar(128),
    checkpoint jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(checkpoint) = 'object'),
    error_code varchar(100),
    error_message text,
    created_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    finished_at timestamptz,
    UNIQUE (project_id, requested_by, pipeline_id, idempotency_key),
    FOREIGN KEY (project_id, pipeline_id) REFERENCES pipeline_definitions(project_id, pipeline_id)
);
CREATE INDEX pipeline_runs_project_status_idx ON pipeline_runs(project_id, status, created_at DESC, run_id);
COMMENT ON TABLE pipeline_runs IS '含幂等键、输入版本、运行快照及断点的加工任务';
COMMENT ON COLUMN pipeline_runs.input_version_ids IS '控制面版本标识的远程引用，版本存在性与项目归属由服务接口校验';

-- 编辑流水线定义不能改变已经提交任务所绑定的内容。
CREATE FUNCTION reject_pipeline_run_snapshot_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.run_id, NEW.project_id, NEW.pipeline_id, NEW.requested_by, NEW.idempotency_key, NEW.request_hash,
           NEW.definition_snapshot, NEW.input_version_ids, NEW.split)
       IS DISTINCT FROM
       ROW(OLD.run_id, OLD.project_id, OLD.pipeline_id, OLD.requested_by, OLD.idempotency_key, OLD.request_hash,
           OLD.definition_snapshot, OLD.input_version_ids, OLD.split) THEN
        RAISE EXCEPTION 'Pipeline run snapshot is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER pipeline_runs_snapshot_immutable BEFORE UPDATE ON pipeline_runs
    FOR EACH ROW EXECUTE FUNCTION reject_pipeline_run_snapshot_change();
