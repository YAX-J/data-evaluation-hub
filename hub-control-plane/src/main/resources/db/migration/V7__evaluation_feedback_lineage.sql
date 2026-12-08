-- 复用版本血缘图记录实际评测来源及稳定错误标签。
ALTER TABLE lineage_edges ADD COLUMN error_tags jsonb NOT NULL DEFAULT '[]'::jsonb
    CHECK (jsonb_typeof(error_tags) = 'array');

ALTER TABLE dataset_versions ADD UNIQUE (project_id, dataset_id, version_id);

CREATE TABLE dataset_feedback_versions (
    project_id varchar(128) NOT NULL,
    dataset_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    eval_task_id varchar(128) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (project_id, version_id),
    FOREIGN KEY (project_id, dataset_id, version_id)
        REFERENCES dataset_versions(project_id, dataset_id, version_id)
);
