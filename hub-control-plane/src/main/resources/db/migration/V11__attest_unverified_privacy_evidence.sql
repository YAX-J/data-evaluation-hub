-- V8 旧自动证据仅来自样本标签。V11 允许为此类发布快照追加独立人工确认。
CREATE OR REPLACE FUNCTION protect_historical_privacy_attestation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'INSERT' THEN
        RAISE EXCEPTION 'Dataset privacy attestation is append only' USING ERRCODE = '23514';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM dataset_versions
        WHERE project_id = NEW.project_id AND dataset_id = NEW.dataset_id AND version_id = NEW.version_id
          AND status = 'PUBLISHED' AND privacy_status = 'PASSED'
          AND (privacy_evidence_kind IS NULL
            OR (privacy_evidence_kind = 'OPERATOR_REDACTION' AND privacy_verified_content_hash IS NULL))
    ) THEN
        RAISE EXCEPTION 'Dataset version is not eligible for historical privacy attestation' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
