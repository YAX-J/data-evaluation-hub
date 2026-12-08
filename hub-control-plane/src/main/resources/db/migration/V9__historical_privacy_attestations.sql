-- 历史发布快照的管理员确认独立保存，不更新版本或样本。
CREATE TABLE dataset_version_privacy_attestations (
    project_id varchar(128) NOT NULL,
    dataset_id varchar(128) NOT NULL,
    version_id varchar(128) NOT NULL,
    attested_by varchar(128) NOT NULL REFERENCES user_accounts(subject_id),
    attested_at timestamptz NOT NULL DEFAULT now(),
    reason varchar(1000) NOT NULL CHECK (btrim(reason) <> ''),
    PRIMARY KEY (project_id, version_id),
    FOREIGN KEY (project_id, dataset_id) REFERENCES datasets(project_id, dataset_id),
    FOREIGN KEY (project_id, version_id) REFERENCES dataset_versions(project_id, version_id)
);

CREATE FUNCTION protect_historical_privacy_attestation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'INSERT' THEN
        RAISE EXCEPTION 'Dataset privacy attestation is append only' USING ERRCODE = '23514';
    END IF;
    -- V8 约束禁止新发布行没有证据。符合下列条件的行来自 V8 之前的发布。
    IF NOT EXISTS (
        SELECT 1 FROM dataset_versions
        WHERE project_id = NEW.project_id AND dataset_id = NEW.dataset_id AND version_id = NEW.version_id
          AND status = 'PUBLISHED' AND privacy_status = 'PASSED' AND privacy_evidence_kind IS NULL
    ) THEN
        RAISE EXCEPTION 'Dataset version is not eligible for historical privacy attestation' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER dataset_version_privacy_attestations_protected
    BEFORE INSERT OR UPDATE OR DELETE ON dataset_version_privacy_attestations
    FOR EACH ROW EXECUTE FUNCTION protect_historical_privacy_attestation();
