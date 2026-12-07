package com.hub.core.vo.pipeline;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线持久化运行及统计视图。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineRunVO {

    /** 加工运行标识。 */
    private String id;

    /** 冻结时的流水线名称。 */
    private String name;

    /** 持久化运行状态。 */
    private String status;

    /** 真实进度百分比。 */
    private int progress;

    /** 提交时间。 */
    private OffsetDateTime createdAt;

    /** 不含输入载荷的安全错误码。 */
    private String error;

    /** 实际产出版本，尚未完成时为空。 */
    private String outputVersionId;

    /** 控制面预算与租约任务。 */
    private String taskId;

    /** 节点级实际统计。 */
    private List<PipelineNodeMetricsVO> nodes;

    /** 本运行固定输入和新产出所属数据集，供页面定位结果。 */
    private String datasetId;
}
