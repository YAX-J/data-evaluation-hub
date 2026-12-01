# hub-core

核心领域契约与 Java SPI 接口模块。保持零重框架耦合，仅承载跨模块共享的不可变契约与抽象接口。

## 包职责规划

- `com.hub.core.contract`：`DataContract`、`DataSample`、`DatasetVersion`、`DataSplit`（`TRAIN`/`EVAL`/`GOLD`）等不可变契约模型
- `com.hub.core.sut`：`SutAdapter` SPI 接口、`SutConfig` 与 `PredictionResult`（含延迟/Token/轨迹字段）
- `com.hub.core.pipeline`：`DataOperator`（`RowOperator`/`BatchOperator`）SPI、`PipelineContext` 与算子统计模型
- `com.hub.core.eval`：`Evaluator` SPI、`MetricScore`、`EvalMode`（`POINTWISE`/`PAIRWISE`）与评测上下文
- `com.hub.core.gate`：`GatePolicy`、`GateRule` 与 `GateExecutionResult` 门禁判定契约
- `com.hub.core.exception`：统一领域异常基类与标准化错误码定义
