-- 评测服务拥有被测对象、套件、任务和门禁，项目及数据版本只保存远程标识。
CREATE TABLE eval_targets (
    target_id varchar(128) PRIMARY KEY CHECK (btrim(target_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    sut_version varchar(128) NOT NULL CHECK (btrim(sut_version) <> ''),
    adapter_id varchar(128) NOT NULL CHECK (btrim(adapter_id) <> ''),
    endpoint text,
    credential_ref varchar(200),
    config jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(config) = 'object'),
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, target_id),
    UNIQUE (project_id, name, sut_version)
);
COMMENT ON TABLE eval_targets IS '版本化被测对象；模型密钥仅保存凭证引用，不能保存明文密钥';

CREATE TABLE eval_suites (
    suite_id varchar(128) PRIMARY KEY CHECK (btrim(suite_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    dataset_id varchar(128) NOT NULL CHECK (btrim(dataset_id) <> ''),
    dataset_version_id varchar(128) NOT NULL CHECK (btrim(dataset_version_id) <> ''),
    split varchar(8) NOT NULL CHECK (split IN ('EVAL', 'GOLD')),
    evaluator_snapshot jsonb NOT NULL CHECK (jsonb_typeof(evaluator_snapshot) = 'array' AND jsonb_array_length(evaluator_snapshot) > 0),
    config jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(config) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, suite_id)
);
CREATE INDEX eval_suites_project_idx ON eval_suites(project_id, created_at DESC, suite_id);
COMMENT ON TABLE eval_suites IS '生成后不可变的评测套件，禁止绑定训练分区';

CREATE TABLE eval_tasks (
    task_id varchar(128) PRIMARY KEY CHECK (btrim(task_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    suite_id varchar(128) NOT NULL,
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    requested_by varchar(128) NOT NULL CHECK (btrim(requested_by) <> ''),
    idempotency_key varchar(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    config_snapshot jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(config_snapshot) = 'object'),
    status varchar(16) NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    completed_samples bigint NOT NULL DEFAULT 0 CHECK (completed_samples >= 0),
    total_samples bigint NOT NULL DEFAULT 0 CHECK (total_samples >= completed_samples),
    checkpoint jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(checkpoint) = 'object'),
    error_code varchar(100),
    error_message text,
    created_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    finished_at timestamptz,
    UNIQUE (project_id, task_id),
    UNIQUE (project_id, suite_id, task_id),
    UNIQUE (project_id, requested_by, idempotency_key),
    FOREIGN KEY (project_id, suite_id) REFERENCES eval_suites(project_id, suite_id)
);
CREATE INDEX eval_tasks_project_status_idx ON eval_tasks(project_id, status, created_at DESC, task_id);

CREATE TABLE eval_task_targets (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    target_id varchar(128) NOT NULL,
    sut_version varchar(128) NOT NULL CHECK (btrim(sut_version) <> ''),
    config_hash char(64) NOT NULL CHECK (config_hash ~ '^[0-9a-f]{64}$'),
    invocation_snapshot jsonb NOT NULL CHECK (jsonb_typeof(invocation_snapshot) = 'object'),
    PRIMARY KEY (project_id, task_id, target_id),
    FOREIGN KEY (project_id, task_id) REFERENCES eval_tasks(project_id, task_id),
    FOREIGN KEY (project_id, target_id) REFERENCES eval_targets(project_id, target_id)
);
COMMENT ON TABLE eval_task_targets IS '任务提交时固定 SUT 版本与配置指纹，原始模型凭证不进入快照';

CREATE TABLE gate_policies (
    policy_id varchar(128) PRIMARY KEY CHECK (btrim(policy_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    suite_id varchar(128) NOT NULL,
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    baseline_task_id varchar(128),
    baseline_missing_behavior varchar(40) NOT NULL DEFAULT 'BLOCK'
        CHECK (baseline_missing_behavior IN ('BLOCK', 'ABSOLUTE_ONLY_WITH_WARNING')),
    rules jsonb NOT NULL CHECK (jsonb_typeof(rules) = 'array' AND jsonb_array_length(rules) > 0),
    enabled boolean NOT NULL DEFAULT true,
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, policy_id),
    UNIQUE (project_id, suite_id, policy_id),
    FOREIGN KEY (project_id, suite_id) REFERENCES eval_suites(project_id, suite_id),
    FOREIGN KEY (project_id, suite_id, baseline_task_id) REFERENCES eval_tasks(project_id, suite_id, task_id)
);
CREATE INDEX gate_policies_project_idx ON gate_policies(project_id, updated_at DESC, policy_id);

CREATE TABLE gate_executions (
    execution_id varchar(128) PRIMARY KEY CHECK (btrim(execution_id) <> ''),
    project_id varchar(128) NOT NULL CHECK (btrim(project_id) <> ''),
    policy_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    suite_id varchar(128) NOT NULL,
    requested_by varchar(128) NOT NULL CHECK (btrim(requested_by) <> ''),
    idempotency_key varchar(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    status varchar(8) NOT NULL CHECK (status IN ('PASS', 'FAIL', 'WARN')),
    policy_snapshot jsonb NOT NULL CHECK (jsonb_typeof(policy_snapshot) = 'object'),
    reasons jsonb NOT NULL CHECK (jsonb_typeof(reasons) = 'array'),
    rule_results jsonb NOT NULL CHECK (jsonb_typeof(rule_results) = 'array'),
    commit_sha varchar(128),
    mr_id varchar(128),
    pipeline_url text,
    evaluated_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (project_id, suite_id, policy_id) REFERENCES gate_policies(project_id, suite_id, policy_id),
    FOREIGN KEY (project_id, suite_id, task_id) REFERENCES eval_tasks(project_id, suite_id, task_id),
    UNIQUE (project_id, requested_by, policy_id, idempotency_key)
);
CREATE INDEX gate_executions_project_task_idx ON gate_executions(project_id, task_id, evaluated_at DESC, execution_id);
COMMENT ON TABLE gate_executions IS '不可变门禁审计记录，保存判定时规则快照和全部明细';

-- 套件与执行审计采用追加方式，修改规则或评测配置必须创建新对象。
CREATE FUNCTION reject_immutable_eval_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Evaluation snapshot is immutable' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER eval_suites_immutable BEFORE UPDATE OR DELETE ON eval_suites
    FOR EACH ROW EXECUTE FUNCTION reject_immutable_eval_change();
CREATE TRIGGER eval_task_targets_immutable BEFORE UPDATE OR DELETE ON eval_task_targets
    FOR EACH ROW EXECUTE FUNCTION reject_immutable_eval_change();
CREATE TRIGGER gate_executions_immutable BEFORE UPDATE OR DELETE ON gate_executions
    FOR EACH ROW EXECUTE FUNCTION reject_immutable_eval_change();

CREATE FUNCTION reject_eval_task_snapshot_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.task_id, NEW.project_id, NEW.suite_id, NEW.requested_by, NEW.idempotency_key, NEW.request_hash, NEW.config_snapshot)
       IS DISTINCT FROM
       ROW(OLD.task_id, OLD.project_id, OLD.suite_id, OLD.requested_by, OLD.idempotency_key, OLD.request_hash, OLD.config_snapshot) THEN
        RAISE EXCEPTION 'Evaluation task snapshot is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER eval_tasks_snapshot_immutable BEFORE UPDATE ON eval_tasks
    FOR EACH ROW EXECUTE FUNCTION reject_eval_task_snapshot_change();
