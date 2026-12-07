-- 只新增控制面表与约束，不修改历史冻结版本或既有迁移。
ALTER TABLE async_tasks DROP CONSTRAINT async_tasks_type_check;
ALTER TABLE async_tasks ADD CONSTRAINT async_tasks_type_check
    CHECK (type IN ('DATASET_IMPORT','LEAKAGE_SCAN','PIPELINE','EVALUATION','GATE_EVALUATION'));

CREATE TABLE dataset_leakage_scans (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    candidate_hash char(64) NOT NULL,
    baseline_fingerprint char(64) NOT NULL,
    ngram_size integer NOT NULL CHECK (ngram_size BETWEEN 1 AND 10),
    similarity_threshold double precision NOT NULL CHECK (similarity_threshold > 0 AND similarity_threshold <= 1),
    max_pollution_rate double precision NOT NULL CHECK (max_pollution_rate >= 0 AND max_pollution_rate <= 1),
    candidate_count bigint NOT NULL CHECK (candidate_count > 0),
    scanned_count bigint NOT NULL DEFAULT 0 CHECK (scanned_count >= 0 AND scanned_count <= candidate_count),
    status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PASSED','FAILED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    completed_at timestamptz,
    PRIMARY KEY (project_id,task_id),
    FOREIGN KEY (project_id,task_id) REFERENCES async_tasks(project_id,task_id),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id),
    CHECK ((status = 'PENDING' AND completed_at IS NULL)
        OR (status <> 'PENDING' AND completed_at IS NOT NULL AND scanned_count = candidate_count))
);
CREATE TABLE dataset_leakage_training (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    PRIMARY KEY (project_id,task_id,version_id),
    FOREIGN KEY (project_id,task_id) REFERENCES dataset_leakage_scans(project_id,task_id),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id)
);
CREATE TABLE dataset_leakage_matches (
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    sample_id varchar(128) NOT NULL,
    training_version_id varchar(128) NOT NULL,
    training_sample_id varchar(128) NOT NULL,
    method varchar(100) NOT NULL,
    similarity double precision NOT NULL CHECK (similarity >= 0 AND similarity <= 1),
    PRIMARY KEY (project_id,task_id,sample_id),
    FOREIGN KEY (project_id,task_id) REFERENCES dataset_leakage_scans(project_id,task_id),
    FOREIGN KEY (project_id,training_version_id,training_sample_id)
        REFERENCES dataset_sample_index(project_id,version_id,sample_id)
);
ALTER TABLE dataset_versions ADD COLUMN leakage_scan_task_id varchar(128);
ALTER TABLE dataset_versions ADD CONSTRAINT version_leakage_scan_fk
    FOREIGN KEY (project_id,leakage_scan_task_id) REFERENCES dataset_leakage_scans(project_id,task_id);
CREATE INDEX leakage_scan_version_idx ON dataset_leakage_scans(project_id,version_id,created_at DESC,task_id);

-- 报告输入与训练集合不可更换，完成报告不可修改，正文仅保存在原私有分片。
CREATE FUNCTION protect_leakage_report() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status <> 'PENDING' THEN
        RAISE EXCEPTION 'Completed leakage report is immutable' USING ERRCODE = '23514';
    END IF;
    IF (NEW.project_id,NEW.task_id,NEW.version_id,NEW.candidate_hash,NEW.baseline_fingerprint,
        NEW.ngram_size,NEW.similarity_threshold,NEW.max_pollution_rate,NEW.candidate_count)
        IS DISTINCT FROM
       (OLD.project_id,OLD.task_id,OLD.version_id,OLD.candidate_hash,OLD.baseline_fingerprint,
        OLD.ngram_size,OLD.similarity_threshold,OLD.max_pollution_rate,OLD.candidate_count)
        OR NEW.scanned_count < OLD.scanned_count THEN
        RAISE EXCEPTION 'Leakage input and progress are protected' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER leakage_report_protected BEFORE UPDATE OR DELETE ON dataset_leakage_scans
    FOR EACH ROW EXECUTE FUNCTION protect_leakage_report();
CREATE TRIGGER leakage_training_immutable BEFORE UPDATE OR DELETE ON dataset_leakage_training
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();

CREATE TABLE dataset_sharing_requests (
    request_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL,
    dataset_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    target_visibility varchar(16) NOT NULL CHECK (target_visibility IN ('SHARED','PUBLIC')),
    expected_visibility varchar(16) NOT NULL CHECK (expected_visibility IN ('PRIVATE','SHARED','PUBLIC')),
    status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    requested_by varchar(128) NOT NULL REFERENCES user_accounts(subject_id),
    reason varchar(1000) NOT NULL CHECK (btrim(reason) <> ''),
    decision_by varchar(128) REFERENCES user_accounts(subject_id),
    decision_reason varchar(1000),
    created_at timestamptz NOT NULL DEFAULT now(),
    decided_at timestamptz,
    UNIQUE (project_id,request_id),
    FOREIGN KEY (project_id,dataset_id) REFERENCES datasets(project_id,dataset_id),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id),
    CHECK ((status = 'PENDING' AND decision_by IS NULL AND decided_at IS NULL)
        OR (status <> 'PENDING' AND decision_by IS NOT NULL AND decided_at IS NOT NULL
            AND decision_reason IS NOT NULL AND btrim(decision_reason) <> ''))
);
CREATE TABLE dataset_shared_versions (
    project_id varchar(128) NOT NULL,
    dataset_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    request_id varchar(128) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (project_id,dataset_id,version_id),
    FOREIGN KEY (project_id,dataset_id) REFERENCES datasets(project_id,dataset_id),
    FOREIGN KEY (project_id,version_id) REFERENCES dataset_versions(project_id,version_id),
    FOREIGN KEY (project_id,request_id) REFERENCES dataset_sharing_requests(project_id,request_id)
);
CREATE TABLE dataset_readonly_references (
    reference_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    source_project_id varchar(128) NOT NULL,
    source_dataset_id varchar(128) NOT NULL,
    source_version_id varchar(128) NOT NULL,
    created_by varchar(128) NOT NULL REFERENCES user_accounts(subject_id),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (project_id <> source_project_id),
    UNIQUE (project_id,reference_id),
    UNIQUE (project_id,source_project_id,source_dataset_id,source_version_id),
    FOREIGN KEY (source_project_id,source_dataset_id,source_version_id)
        REFERENCES dataset_shared_versions(project_id,dataset_id,version_id)
);
-- 每次提交键都绑定实际引用，重复引用不能丢失键到结果的映射。
CREATE TABLE dataset_reference_keys (
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    key_hash char(64) NOT NULL,
    reference_id varchar(128) NOT NULL,
    PRIMARY KEY (project_id,key_hash),
    FOREIGN KEY (project_id,reference_id) REFERENCES dataset_readonly_references(project_id,reference_id)
);
CREATE TRIGGER reference_keys_immutable BEFORE UPDATE OR DELETE ON dataset_reference_keys
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();

CREATE TRIGGER readonly_references_immutable BEFORE UPDATE OR DELETE ON dataset_readonly_references
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();

-- 与所有资产写操作共用项目锁，防止并发插边构成环；发布后的子血缘仍由 V1 保护。
CREATE FUNCTION reject_lineage_cycle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM projects WHERE project_id=NEW.project_id FOR UPDATE;
    IF NEW.parent_version_id = NEW.child_version_id OR EXISTS (
        WITH RECURSIVE descendants(version_id) AS (
            SELECT NEW.child_version_id
            UNION
            SELECT e.child_version_id FROM lineage_edges e JOIN descendants d ON e.parent_version_id=d.version_id
            WHERE e.project_id=NEW.project_id AND e.edge_id <> NEW.edge_id
        ) SELECT 1 FROM descendants WHERE version_id=NEW.parent_version_id
    ) THEN
        RAISE EXCEPTION 'Lineage cycle is forbidden' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER lineage_cycle_protected BEFORE INSERT OR UPDATE ON lineage_edges
    FOR EACH ROW EXECUTE FUNCTION reject_lineage_cycle();

-- 保留历史快照，新增或更新行必须遵守分区硬隔离。
ALTER TABLE dataset_versions ADD CONSTRAINT published_splits_are_isolated
    CHECK (status <> 'PUBLISHED' OR train_count=0 OR (eval_count=0 AND gold_count=0)) NOT VALID;

CREATE FUNCTION protect_sharing_decision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status <> 'PENDING' THEN
        RAISE EXCEPTION 'Sharing decision is immutable' USING ERRCODE = '23514';
    END IF;
    IF (NEW.request_id,NEW.project_id,NEW.dataset_id,NEW.version_id,NEW.target_visibility,
        NEW.expected_visibility,NEW.requested_by,NEW.reason,NEW.created_at) IS DISTINCT FROM
       (OLD.request_id,OLD.project_id,OLD.dataset_id,OLD.version_id,OLD.target_visibility,
        OLD.expected_visibility,OLD.requested_by,OLD.reason,OLD.created_at) THEN
        RAISE EXCEPTION 'Sharing input is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sharing_decision_protected BEFORE UPDATE OR DELETE ON dataset_sharing_requests
    FOR EACH ROW EXECUTE FUNCTION protect_sharing_decision();

CREATE FUNCTION require_approved_shared_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT FROM dataset_versions v JOIN dataset_sharing_requests r
          ON r.project_id=v.project_id AND r.dataset_id=v.dataset_id AND r.version_id=v.version_id
        WHERE v.project_id=NEW.project_id AND v.dataset_id=NEW.dataset_id AND v.version_id=NEW.version_id
          AND r.request_id=NEW.request_id AND r.status='APPROVED'
          AND v.status='PUBLISHED' AND v.privacy_status='PASSED' AND v.leakage_status='PASSED'
    ) THEN
        RAISE EXCEPTION 'Shared version requires approved sanitized snapshot' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER shared_version_approved BEFORE INSERT OR UPDATE ON dataset_shared_versions
    FOR EACH ROW EXECUTE FUNCTION require_approved_shared_version();
COMMENT ON TABLE dataset_leakage_scans IS '固定候选、训练基线与策略的异步扫描报告，疑似项只保留标识';
COMMENT ON TABLE dataset_shared_versions IS '明确批准的发布快照白名单，不包含源项目未来或私有草稿';
COMMENT ON TABLE dataset_readonly_references IS '目标项目的只读引用，不授予源项目成员资格或写权限';
