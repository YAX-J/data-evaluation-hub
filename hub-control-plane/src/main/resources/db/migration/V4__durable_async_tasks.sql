-- 任务、配额与审计在同一控制面事务中提交，租约代次隔离失效 Worker。
CREATE TABLE async_tasks (
    task_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    created_by varchar(128) NOT NULL REFERENCES user_accounts(subject_id),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    type varchar(32) NOT NULL CHECK (type IN ('DATASET_IMPORT','PIPELINE','EVALUATION','GATE_EVALUATION')),
    priority integer NOT NULL CHECK (priority BETWEEN 0 AND 100),
    status varchar(16) NOT NULL CHECK (status IN ('QUEUED','PENDING','RUNNING','PAUSED','SUCCEEDED','FAILED','CANCELLED')),
    idempotency_key varchar(128) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    checkpoint jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(checkpoint) = 'object'),
    quota_reservation_id varchar(128) NOT NULL UNIQUE REFERENCES quota_reservations(reservation_id),
    progress integer NOT NULL DEFAULT 0 CHECK (progress BETWEEN 0 AND 100),
    actual_storage_bytes bigint NOT NULL DEFAULT 0 CHECK (actual_storage_bytes >= 0),
    actual_tokens bigint NOT NULL DEFAULT 0 CHECK (actual_tokens >= 0),
    cost numeric(20,6) NOT NULL DEFAULT 0 CHECK (cost >= 0),
    cancel_requested boolean NOT NULL DEFAULT false,
    worker_id varchar(128),
    lease_hash char(64),
    lease_until timestamptz,
    attempt integer NOT NULL DEFAULT 0 CHECK (attempt >= 0),
    error varchar(300),
    output_version_id varchar(128),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, task_id),
    UNIQUE (project_id, created_by, idempotency_key),
    CHECK ((status = 'RUNNING' AND worker_id IS NOT NULL AND lease_hash IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'RUNNING' AND worker_id IS NULL AND lease_until IS NULL)),
    CHECK (status <> 'SUCCEEDED' OR progress = 100)
);
CREATE INDEX async_tasks_queue_idx ON async_tasks(type, priority DESC, created_at, task_id)
    WHERE status IN ('QUEUED','PENDING','RUNNING');
CREATE INDEX async_tasks_project_idx ON async_tasks(project_id, created_at DESC, task_id);
COMMENT ON TABLE async_tasks IS '持久化任务及领取断点；终态资源消耗用于同事务幂等配额结算';

CREATE TABLE task_events (
    event_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    status varchar(16) NOT NULL,
    attempt integer NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (project_id, task_id) REFERENCES async_tasks(project_id, task_id)
);
CREATE INDEX task_events_project_task_idx ON task_events(project_id, task_id, occurred_at);
COMMENT ON TABLE task_events IS 'Kafka 载荷的持久化来源；本轮不声明已经提供事件投递';

CREATE FUNCTION protect_async_task() RETURNS trigger LANGUAGE plpgsql AS $$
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
        OR NEW.actual_storage_bytes > reserved.storage_bytes OR NEW.actual_tokens > reserved.tokens THEN
        RAISE EXCEPTION 'Task quota binding or consumption is invalid' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER async_tasks_protected BEFORE INSERT OR UPDATE OR DELETE ON async_tasks
    FOR EACH ROW EXECUTE FUNCTION protect_async_task();

CREATE TRIGGER task_events_immutable BEFORE UPDATE OR DELETE ON task_events
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();
