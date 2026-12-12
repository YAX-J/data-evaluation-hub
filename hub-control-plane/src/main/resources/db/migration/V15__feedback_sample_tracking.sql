-- 随草稿在同一事务写入，即使源文件尚未导入也能定位失败样本。
CREATE TABLE dataset_feedback_samples (
    project_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    sample_id varchar(128) NOT NULL,
    PRIMARY KEY (project_id, version_id, sample_id),
    FOREIGN KEY (project_id, version_id) REFERENCES dataset_feedback_versions(project_id, version_id)
);
CREATE INDEX feedback_source_run_idx ON dataset_feedback_versions(project_id, eval_task_id, created_at DESC, version_id DESC);
CREATE INDEX feedback_sample_lookup_idx ON dataset_feedback_samples(project_id, sample_id, version_id);

-- 旧版本仅恢复确实落库的样本，其余由评测侧旧收据提供版本引用。
INSERT INTO dataset_feedback_samples(project_id,version_id,sample_id)
SELECT f.project_id,f.version_id,s.sample_id
FROM dataset_feedback_versions f JOIN dataset_sample_index s USING(project_id,version_id);
