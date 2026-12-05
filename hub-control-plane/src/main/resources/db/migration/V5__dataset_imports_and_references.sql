-- 导入完成和审核结论均有实际来源，导入成功不自动冒充审核通过。
-- 历史发布行受 V1 保护，使用列默认值兼容它们，不对冻结行发 UPDATE。
ALTER TABLE dataset_versions ADD COLUMN import_complete boolean NOT NULL DEFAULT true;
UPDATE dataset_versions SET import_complete = false WHERE status = 'DRAFT';
ALTER TABLE dataset_versions ALTER COLUMN import_complete SET DEFAULT false;
ALTER TABLE dataset_versions ADD CONSTRAINT published_import_complete CHECK (status <> 'PUBLISHED' OR import_complete);
ALTER TABLE dataset_versions ADD COLUMN import_task_id varchar(128);
ALTER TABLE dataset_versions ADD CONSTRAINT dataset_import_task_fk
    FOREIGN KEY (project_id,import_task_id) REFERENCES async_tasks(project_id,task_id);

CREATE TABLE dataset_shards (
    project_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    shard_index integer NOT NULL CHECK (shard_index >= 0),
    object_key text NOT NULL,
    object_version_id text NOT NULL CHECK (btrim(object_version_id) <> ''),
    sample_count integer NOT NULL CHECK (sample_count > 0),
    storage_bytes bigint NOT NULL CHECK (storage_bytes > 0),
    PRIMARY KEY (project_id,version_id,shard_index),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id)
);
COMMENT ON TABLE dataset_shards IS '已提交的私有 Parquet 分片，固定 S3 版本标识以防读到后续覆盖内容';

CREATE TABLE dataset_sample_index (
    project_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    sample_id varchar(128) NOT NULL CHECK (btrim(sample_id) <> ''),
    ordinal bigint NOT NULL CHECK (ordinal >= 0),
    split varchar(8) NOT NULL CHECK (split IN ('TRAIN','EVAL','GOLD')),
    content_hash char(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    shard_index integer NOT NULL,
    row_index integer NOT NULL CHECK (row_index >= 0),
    PRIMARY KEY (project_id,version_id,sample_id),
    UNIQUE (project_id,version_id,ordinal),
    FOREIGN KEY (project_id,version_id,shard_index) REFERENCES dataset_shards(project_id,version_id,shard_index)
);
CREATE INDEX dataset_sample_diff_idx ON dataset_sample_index(project_id,version_id,sample_id);
COMMENT ON TABLE dataset_sample_index IS '用于完整 Diff 与分页定位的样本目录，不保存完整原始载荷';

CREATE TABLE dataset_refs (
    project_id varchar(128) NOT NULL,
    dataset_id varchar(128) NOT NULL,
    kind varchar(8) NOT NULL CHECK (kind IN ('BRANCH','TAG')),
    name varchar(80) NOT NULL CHECK (name ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$'),
    version_id varchar(128) NOT NULL,
    PRIMARY KEY (project_id,dataset_id,kind,name),
    FOREIGN KEY (project_id,dataset_id) REFERENCES datasets(project_id,dataset_id),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id)
);

CREATE TABLE dataset_reviews (
    review_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    reviewed_by varchar(128) NOT NULL REFERENCES user_accounts(subject_id),
    privacy_passed boolean NOT NULL,
    leakage_passed boolean NOT NULL,
    reason varchar(1000) NOT NULL CHECK (btrim(reason) <> ''),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id)
);
CREATE TRIGGER dataset_reviews_immutable BEFORE UPDATE OR DELETE ON dataset_reviews
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();

CREATE FUNCTION protect_dataset_content() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    version_status varchar(16);
BEGIN
    IF TG_OP <> 'INSERT' THEN
        SELECT status INTO version_status FROM dataset_versions
            WHERE project_id = OLD.project_id AND version_id = OLD.version_id FOR UPDATE;
        IF version_status = 'PUBLISHED' THEN
            RAISE EXCEPTION 'Published dataset content is immutable' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF TG_OP <> 'DELETE' THEN
        SELECT status INTO version_status FROM dataset_versions
            WHERE project_id = NEW.project_id AND version_id = NEW.version_id FOR UPDATE;
        IF version_status = 'PUBLISHED' THEN
            RAISE EXCEPTION 'Published dataset content is immutable' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    RETURN OLD;
END;
$$;
CREATE TRIGGER dataset_shards_immutable BEFORE INSERT OR UPDATE OR DELETE ON dataset_shards
    FOR EACH ROW EXECUTE FUNCTION protect_dataset_content();
CREATE TRIGGER dataset_samples_immutable BEFORE INSERT OR UPDATE OR DELETE ON dataset_sample_index
    FOR EACH ROW EXECUTE FUNCTION protect_dataset_content();

CREATE FUNCTION protect_dataset_reference() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'INSERT' AND OLD.kind = 'TAG' THEN
        RAISE EXCEPTION 'Dataset tag is immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP <> 'DELETE' THEN
        IF NOT EXISTS (SELECT FROM dataset_versions WHERE project_id = NEW.project_id
            AND dataset_id = NEW.dataset_id AND version_id = NEW.version_id AND status = 'PUBLISHED') THEN
            RAISE EXCEPTION 'Reference requires published version in same dataset' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    RETURN OLD;
END;
$$;
CREATE TRIGGER dataset_refs_protected BEFORE INSERT OR UPDATE OR DELETE ON dataset_refs
    FOR EACH ROW EXECUTE FUNCTION protect_dataset_reference();

-- 终态任务的临时源文件可重试清理，清理进度不修改已经冻结的任务或版本。
CREATE TABLE dataset_source_cleanup (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    cleaned_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id,task_id),
    FOREIGN KEY (project_id,task_id) REFERENCES async_tasks(project_id,task_id)
);
