-- 仅保存控制面创建的版本引用，不复制来源样本或目标数据。
CREATE TABLE evaluation_feedback_receipts (
    project_id varchar(128) NOT NULL,
    eval_task_id varchar(128) NOT NULL,
    sample_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (project_id, eval_task_id, sample_id, version_id),
    FOREIGN KEY (project_id, eval_task_id) REFERENCES eval_tasks(project_id, task_id)
);
