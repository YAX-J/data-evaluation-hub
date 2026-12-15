-- 复核只追加到评测库，不更新自动评分和冻结样本。
CREATE TABLE answer_reviews (
    id bigserial PRIMARY KEY,
    project_id varchar(128) NOT NULL,
    task_id varchar(128) NOT NULL,
    target_id varchar(128) NOT NULL,
    sample_id varchar(128) NOT NULL,
    answer_fingerprint char(64) NOT NULL,
    reviewer_id varchar(128) NOT NULL,
    request_id uuid NOT NULL,
    verdict varchar(16) NOT NULL CHECK (verdict IN ('CORRECT', 'INCORRECT', 'UNSURE')),
    contains_facts boolean,
    comment varchar(1000) NOT NULL,
    reviewed_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, reviewer_id, request_id)
);

CREATE INDEX answer_reviews_history ON answer_reviews
    (project_id, task_id, target_id, sample_id, answer_fingerprint, id DESC);
