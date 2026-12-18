-- 既有策略始终保留固定基线语义。
ALTER TABLE gate_policies ADD COLUMN baseline_mode varchar(32) NOT NULL DEFAULT 'STATIC_TASK'
    CHECK (baseline_mode IN ('STATIC_TASK', 'LAST_PASSED_RELEASE'));
CREATE INDEX gate_release_history ON gate_executions(project_id, suite_id, evaluated_at DESC) WHERE status = 'PASS';
CREATE INDEX eval_task_history ON eval_tasks(project_id, suite_id, created_at) WHERE status = 'SUCCEEDED';
