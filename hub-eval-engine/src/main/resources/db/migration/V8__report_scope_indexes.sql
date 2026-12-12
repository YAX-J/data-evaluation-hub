-- 正式榜与预检分开检索，同一发布版本的复评可跨套件定位。
CREATE INDEX eval_tasks_succeeded_sampling_idx
    ON eval_tasks(project_id, suite_id, (config_snapshot->'samplingRate'), created_at DESC, task_id DESC)
    WHERE status='SUCCEEDED';
CREATE INDEX eval_suites_retest_version_idx ON eval_suites(project_id, dataset_version_id, suite_id);
