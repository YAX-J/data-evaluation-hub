ALTER TABLE evaluation_arena_pairs
    ADD COLUMN judge_tokens bigint NOT NULL DEFAULT 0 CHECK (judge_tokens >= 0),
    ADD COLUMN unmetered_judgments integer NOT NULL DEFAULT 0 CHECK (unmetered_judgments >= 0);
