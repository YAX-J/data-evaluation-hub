ALTER TABLE eval_tasks DROP CONSTRAINT eval_tasks_status_check;
ALTER TABLE eval_tasks ADD CONSTRAINT eval_tasks_status_check
    CHECK (status IN ('QUEUED', 'PENDING', 'RUNNING', 'PAUSED', 'SUCCEEDED', 'FAILED', 'CANCELLED'));

-- 旧运行曾只索引成功状态，升级后从控制面权威回执补齐其余投影。
UPDATE eval_tasks SET reconcile_at = now() WHERE status <> 'SUCCEEDED';
CREATE INDEX eval_tasks_project_suite_page_idx ON eval_tasks(project_id, suite_id, created_at DESC, task_id);
