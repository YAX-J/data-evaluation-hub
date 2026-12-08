-- 评测服务保存样本级断点与 ClickHouse 投递状态，控制面只接收聚合进度。
CREATE TABLE inference_run_epochs (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    attempt integer NOT NULL CHECK (attempt > 0),
    PRIMARY KEY (project_id, task_id)
);

CREATE TABLE inference_sample_checkpoints (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    sample_id text NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    succeeded boolean NOT NULL,
    billed_tokens bigint NOT NULL CHECK (billed_tokens >= 0),
    result_json jsonb NOT NULL CHECK (jsonb_typeof(result_json) = 'object'),
    published_revision integer NOT NULL DEFAULT 0 CHECK (published_revision BETWEEN 0 AND revision),
    PRIMARY KEY (project_id, task_id, sample_id),
    FOREIGN KEY (project_id, task_id) REFERENCES inference_run_epochs (project_id, task_id)
);

CREATE INDEX inference_sample_pending_idx
    ON inference_sample_checkpoints (project_id, task_id, sample_id)
    WHERE published_revision < revision;
