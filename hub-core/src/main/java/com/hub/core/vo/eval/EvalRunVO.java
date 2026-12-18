package com.hub.core.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.hub.core.enums.TaskStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 聚合多个真实推理子任务的公开评测进度。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvalRunVO {

    /** 评测任务标识。 */
    private String id;

    /** 任务名称。 */
    private String name;

    /** 固定套件。 */
    private String suiteId;

    /** 被测版本登记列表。 */
    private List<String> sutIds;

    /** 评测开始前绑定的发布提交，普通评测为空。 */
    private String commitSha;

    /** 是否禁止复用预测缓存。 */
    private boolean performanceMode;

    /** 单个被测版本的预占上限。 */
    private long tokenBudget;

    /** 所有子任务已确认的 Token 用量，包含点式裁判。 */
    private long actualTokens;

    /** 所有子任务分别超出预占的 Token 合计。 */
    private long overageTokens;

    /** 聚合子任务状态。 */
    private TaskStatus status;

    /** 任务聚合进度。 */
    private int progress;

    /** 已完成推理样本次数。 */
    private long completedSamples;

    /** 被选样本数乘被测版本数。 */
    private long totalSamples;

    /** 创建时间。 */
    private OffsetDateTime createdAt;

    /** 最近更新时间。 */
    private OffsetDateTime updatedAt;

    /** 安全失败原因。 */
    private String error;

    /** 已关联的被测版本及其权威子任务状态。 */
    private Map<String, TaskStatus> childStatuses;

    /** 已接收的任务仍可取消，即使父任务分发失败。 */
    private boolean cancellable;

    /** 评测过程没有输出数据版本，此字段沿用统一任务契约。 */
    private String outputVersionId;

    /** 每条样本独立重复采样次数，未显式设置时省略。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer repeatN;
}
