-- 仅保存算子的摘要、计数和近重复索引，与节点检查点同事务提交。
CREATE TABLE pipeline_operator_state (
    project_id varchar(128) NOT NULL,
    run_id varchar(128) NOT NULL,
    node_id varchar(128) NOT NULL,
    state_key char(64) NOT NULL,
    state_value text NOT NULL CHECK (octet_length(state_value) <= 17408),
    bands text[] NOT NULL DEFAULT '{}',
    PRIMARY KEY (project_id, run_id, node_id, state_key),
    FOREIGN KEY (project_id, run_id) REFERENCES pipeline_runs (project_id, run_id)
);
CREATE INDEX pipeline_operator_state_bands_idx ON pipeline_operator_state USING gin (bands);
