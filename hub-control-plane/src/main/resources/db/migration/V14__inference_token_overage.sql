-- 仅放宽已发出推理请求的实际用量，预占值与存储硬上限不变。
ALTER TABLE quota_reservations DROP CONSTRAINT quota_reservations_check;
ALTER TABLE quota_reservations ADD CONSTRAINT quota_reservations_settlement CHECK (
    (NOT settled AND actual_storage_bytes IS NULL AND actual_tokens IS NULL) OR
    (settled AND actual_storage_bytes IS NOT NULL AND actual_tokens IS NOT NULL
        AND actual_storage_bytes BETWEEN 0 AND storage_bytes AND actual_tokens >= 0
        AND (actual_tokens <= tokens OR permission = 'EVAL_WRITE'))
);
COMMENT ON TABLE quota_reservations IS '任务预占与实际结算，已发生的推理超额计入项目月用量';

CREATE OR REPLACE FUNCTION protect_async_task() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    reserved quota_reservations%ROWTYPE;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        IF TG_OP = 'DELETE' OR OLD.status IN ('SUCCEEDED','FAILED','CANCELLED') THEN
            RAISE EXCEPTION 'Terminal task is immutable' USING ERRCODE = '23514';
        END IF;
        IF (NEW.project_id,NEW.created_by,NEW.type,NEW.payload,NEW.idempotency_key,NEW.request_hash,NEW.quota_reservation_id)
            IS DISTINCT FROM
            (OLD.project_id,OLD.created_by,OLD.type,OLD.payload,OLD.idempotency_key,OLD.request_hash,OLD.quota_reservation_id) THEN
            RAISE EXCEPTION 'Task input is immutable' USING ERRCODE = '23514';
        END IF;
        IF NEW.progress < OLD.progress OR NEW.actual_storage_bytes < OLD.actual_storage_bytes
            OR NEW.actual_tokens < OLD.actual_tokens OR NEW.cost < OLD.cost THEN
            RAISE EXCEPTION 'Task observations must be monotonic' USING ERRCODE = '23514';
        END IF;
        IF NEW.status <> OLD.status AND NOT (
            (OLD.status IN ('QUEUED','PENDING') AND NEW.status IN ('RUNNING','PAUSED','CANCELLED','FAILED')) OR
            (OLD.status = 'RUNNING' AND NEW.status IN ('PENDING','PAUSED','SUCCEEDED','FAILED','CANCELLED')) OR
            (OLD.status = 'PAUSED' AND NEW.status IN ('QUEUED','CANCELLED','FAILED'))
        ) THEN
            RAISE EXCEPTION 'Invalid task transition' USING ERRCODE = '23514';
        END IF;
    END IF;
    SELECT * INTO reserved FROM quota_reservations WHERE reservation_id = NEW.quota_reservation_id;
    IF reserved.project_id IS DISTINCT FROM NEW.project_id OR reserved.subject_id IS DISTINCT FROM NEW.created_by
        OR NEW.actual_storage_bytes > reserved.storage_bytes OR
        (NEW.actual_tokens > reserved.tokens AND NOT (
            NEW.type = 'EVALUATION' AND COALESCE(NEW.payload->>'kind','') = 'sut-inference-v1'
            AND reserved.permission = 'EVAL_WRITE' AND NEW.status IN ('RUNNING','FAILED','CANCELLED')
        )) THEN
        RAISE EXCEPTION 'Task quota binding or consumption is invalid' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

-- 超额仅来自绑定预占、已经落库且失败或取消的推理任务。
CREATE FUNCTION check_inference_overage() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.actual_tokens > NEW.tokens AND NOT EXISTS (
        SELECT FROM async_tasks t WHERE t.quota_reservation_id = NEW.reservation_id
          AND t.project_id = NEW.project_id AND t.created_by = NEW.subject_id
          AND t.type = 'EVALUATION' AND t.payload->>'kind' = 'sut-inference-v1'
          AND t.status IN ('FAILED','CANCELLED') AND t.actual_tokens = NEW.actual_tokens
    ) THEN
        RAISE EXCEPTION 'Unverified inference overage' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER verified_inference_overage BEFORE INSERT OR UPDATE ON quota_reservations
    FOR EACH ROW EXECUTE FUNCTION check_inference_overage();
