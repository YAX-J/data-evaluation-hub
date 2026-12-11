-- 按项目和冻结父运行查找已接收的推理子任务，包括尚未回写评测库的关联。
CREATE INDEX async_tasks_eval_parent_idx ON async_tasks(project_id, (payload->>'evalRunId'))
    WHERE type='EVALUATION' AND payload->>'kind'='sut-inference-v1';
