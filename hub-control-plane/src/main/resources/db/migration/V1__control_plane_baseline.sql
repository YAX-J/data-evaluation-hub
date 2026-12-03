-- 控制面只拥有项目、权限及资产元数据；加工与评测记录分别保存在其服务数据库。
CREATE TABLE projects (
    project_id varchar(128) PRIMARY KEY CHECK (btrim(project_id) <> ''),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    description text NOT NULL DEFAULT '',
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE projects IS '项目空间；project_id 同时作为租户边界和主键索引';

CREATE TABLE project_members (
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    subject_id varchar(128) NOT NULL CHECK (btrim(subject_id) <> ''),
    role varchar(16) NOT NULL CHECK (role IN ('ADMIN', 'EDITOR', 'VIEWER')),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, subject_id)
);
COMMENT ON TABLE project_members IS '成员身份引用及项目角色，实际身份认证和 RBAC 在 F2.1 实现';

CREATE TABLE datasets (
    dataset_id varchar(128) PRIMARY KEY CHECK (btrim(dataset_id) <> ''),
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    description text NOT NULL DEFAULT '',
    modality varchar(16) NOT NULL CHECK (modality IN ('TEXT', 'CHAT', 'IMAGE', 'AUDIO', 'VIDEO', 'STRUCTURED')),
    visibility varchar(16) NOT NULL DEFAULT 'PRIVATE' CHECK (visibility IN ('PRIVATE', 'SHARED', 'PUBLIC')),
    privacy_status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (privacy_status IN ('PENDING', 'PASSED', 'FAILED')),
    sharing_approved boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, dataset_id),
    CONSTRAINT dataset_sharing_requires_approval CHECK (
        visibility = 'PRIVATE' OR (privacy_status = 'PASSED' AND sharing_approved)
    )
);
CREATE INDEX datasets_project_updated_idx ON datasets(project_id, updated_at DESC, dataset_id);
COMMENT ON TABLE datasets IS '默认私有的数据集资产，跨项目共享必须完成脱敏及审批';

CREATE TABLE dataset_versions (
    version_id varchar(128) PRIMARY KEY CHECK (btrim(version_id) <> ''),
    project_id varchar(128) NOT NULL,
    dataset_id varchar(128) NOT NULL,
    version varchar(128) NOT NULL CHECK (btrim(version) <> ''),
    status varchar(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED')),
    content_hash char(64) CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    storage_uri text CHECK (storage_uri IS NULL OR btrim(storage_uri) <> ''),
    schema_json jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(schema_json) = 'object'),
    sample_count bigint NOT NULL DEFAULT 0 CHECK (sample_count >= 0),
    train_count bigint NOT NULL DEFAULT 0 CHECK (train_count >= 0),
    eval_count bigint NOT NULL DEFAULT 0 CHECK (eval_count >= 0),
    gold_count bigint NOT NULL DEFAULT 0 CHECK (gold_count >= 0),
    privacy_status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (privacy_status IN ('PENDING', 'PASSED', 'FAILED')),
    leakage_status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (leakage_status IN ('PENDING', 'PASSED', 'FAILED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    UNIQUE (project_id, version_id),
    UNIQUE (project_id, dataset_id, version),
    FOREIGN KEY (project_id, dataset_id) REFERENCES datasets(project_id, dataset_id),
    CONSTRAINT published_version_is_complete CHECK (status <> 'PUBLISHED' OR (
        content_hash IS NOT NULL AND storage_uri IS NOT NULL AND published_at IS NOT NULL
        AND privacy_status = 'PASSED' AND leakage_status = 'PASSED'
        AND sample_count::numeric = train_count::numeric + eval_count::numeric + gold_count::numeric
    ))
);
CREATE INDEX dataset_versions_project_dataset_idx ON dataset_versions(project_id, dataset_id, created_at DESC, version_id);
COMMENT ON TABLE dataset_versions IS '草稿可完善，发布后为不可更新或删除的版本快照';
COMMENT ON COLUMN dataset_versions.content_hash IS '发布时固定的内容 SHA-256；数据库只校验格式，内容一致性由业务服务检查';

CREATE TABLE lineage_edges (
    edge_id varchar(128) PRIMARY KEY CHECK (btrim(edge_id) <> ''),
    project_id varchar(128) NOT NULL,
    parent_version_id varchar(128) NOT NULL,
    child_version_id varchar(128) NOT NULL,
    operator_version varchar(200) NOT NULL CHECK (btrim(operator_version) <> ''),
    run_id varchar(128) NOT NULL CHECK (btrim(run_id) <> ''),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (parent_version_id <> child_version_id),
    FOREIGN KEY (project_id, parent_version_id) REFERENCES dataset_versions(project_id, version_id),
    FOREIGN KEY (project_id, child_version_id) REFERENCES dataset_versions(project_id, version_id),
    UNIQUE (project_id, parent_version_id, child_version_id, operator_version, run_id)
);
CREATE INDEX lineage_edges_project_child_idx ON lineage_edges(project_id, child_version_id);
COMMENT ON TABLE lineage_edges IS '仅允许同项目版本关联；完整 DAG 无环、共享引用和操作权限由业务层校验';
COMMENT ON COLUMN lineage_edges.run_id IS '加工或评测服务运行记录的远程引用，不建立跨服务外键';

-- 发布后的版本内容不允许原地改变，防止历史评测无法复现。
CREATE FUNCTION reject_published_version_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'PUBLISHED' THEN
        RAISE EXCEPTION 'Published dataset version is immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER dataset_versions_immutable
    BEFORE UPDATE OR DELETE ON dataset_versions
    FOR EACH ROW EXECUTE FUNCTION reject_published_version_change();

-- 与发布操作锁定相同版本行，避免发布与血缘写入并发造成快照事后变化。
CREATE FUNCTION reject_published_lineage_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    target_project varchar(128);
    target_version varchar(128);
    target_status varchar(16);
BEGIN
    IF TG_OP <> 'INSERT' THEN
        SELECT status INTO target_status FROM dataset_versions
            WHERE project_id = OLD.project_id AND version_id = OLD.child_version_id FOR UPDATE;
        IF target_status = 'PUBLISHED' THEN
            RAISE EXCEPTION 'Published dataset lineage is immutable' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF TG_OP <> 'DELETE' THEN
        target_project := NEW.project_id;
        target_version := NEW.child_version_id;
        SELECT status INTO target_status FROM dataset_versions
            WHERE project_id = target_project AND version_id = target_version FOR UPDATE;
        IF target_status = 'PUBLISHED' THEN
            RAISE EXCEPTION 'Published dataset lineage is immutable' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    RETURN OLD;
END;
$$;
CREATE TRIGGER lineage_edges_immutable
    BEFORE INSERT OR UPDATE OR DELETE ON lineage_edges
    FOR EACH ROW EXECUTE FUNCTION reject_published_lineage_change();
