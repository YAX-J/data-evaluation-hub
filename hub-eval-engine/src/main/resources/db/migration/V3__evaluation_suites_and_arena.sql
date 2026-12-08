-- 套件可以固定仅含 EVAL、GOLD 或两者的发布版本。
ALTER TABLE eval_suites DROP CONSTRAINT eval_suites_split_check;
ALTER TABLE eval_suites ALTER COLUMN split TYPE varchar(12);
ALTER TABLE eval_suites ADD CHECK (split IN ('EVAL', 'GOLD', 'EVAL_GOLD'));

CREATE TABLE evaluation_inference_runs (
    project_id varchar(128) NOT NULL,
    eval_task_id varchar(128) NOT NULL,
    target_id varchar(128) NOT NULL,
    inference_task_id varchar(128) NOT NULL,
    PRIMARY KEY (project_id, eval_task_id, target_id),
    UNIQUE (project_id, inference_task_id),
    FOREIGN KEY (project_id, eval_task_id) REFERENCES eval_tasks (project_id, task_id),
    FOREIGN KEY (project_id, target_id) REFERENCES eval_targets (project_id, target_id)
);

ALTER TABLE inference_sample_checkpoints ADD COLUMN sample_prompt text;

CREATE TABLE evaluation_rubrics (
    project_id varchar(128) NOT NULL,
    rubric_id varchar(80) NOT NULL,
    version varchar(32) NOT NULL,
    name varchar(100) NOT NULL,
    instructions text NOT NULL,
    PRIMARY KEY (project_id, rubric_id, version)
);
CREATE TRIGGER evaluation_rubrics_immutable BEFORE UPDATE OR DELETE ON evaluation_rubrics
    FOR EACH ROW EXECUTE FUNCTION reject_immutable_eval_change();

CREATE TABLE evaluation_arena_pairs (
    project_id varchar(128) NOT NULL,
    pair_id uuid NOT NULL,
    swap_seed uuid NOT NULL,
    eval_task_id varchar(128) NOT NULL,
    sample_id text NOT NULL,
    first_target varchar(128) NOT NULL,
    second_target varchar(128) NOT NULL,
    prompt text NOT NULL,
    first_answer text NOT NULL,
    second_answer text NOT NULL,
    dimensions jsonb NOT NULL,
    votes_required integer NOT NULL CHECK (votes_required BETWEEN 2 AND 10),
    expires_at timestamptz NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'OPEN' CHECK (state IN ('OPEN', 'REVIEW', 'CLOSED')),
    consensus varchar(16),
    agreement double precision,
    judge_outcome varchar(16),
    PRIMARY KEY (project_id, pair_id),
    UNIQUE (project_id, eval_task_id, first_target, second_target, sample_id),
    FOREIGN KEY (project_id, eval_task_id) REFERENCES eval_tasks (project_id, task_id)
);
CREATE INDEX evaluation_arena_next_idx ON evaluation_arena_pairs (project_id, expires_at, pair_id)
    WHERE state = 'OPEN';

CREATE TABLE evaluation_arena_votes (
    project_id varchar(128) NOT NULL,
    pair_id uuid NOT NULL,
    voter_id varchar(128) NOT NULL,
    preference varchar(16) NOT NULL CHECK (preference IN ('FIRST', 'SECOND', 'TIE', 'BOTH_BAD')),
    reason varchar(4000) NOT NULL,
    scores jsonb NOT NULL,
    voted_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, pair_id, voter_id),
    FOREIGN KEY (project_id, pair_id) REFERENCES evaluation_arena_pairs (project_id, pair_id)
);
