package com.hub.core.vo.eval;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 仅封箱后可读取的最终视图。 */
@Data
@AllArgsConstructor
public class ArenaResultVO {

    /** 匿名工作项标识。 */
    private String id;

    /** 固定第一候选项目登记。 */
    private String firstSutId;

    /** 固定第二候选项目登记。 */
    private String secondSutId;

    /** 已结项偏好。 */
    private String outcome;

    /** 有效独立票数。 */
    private long votes;

    /** 相同偏好的票数比例。 */
    private double agreement;

    /** 同向化自动裁判结论。 */
    private String judgeOutcome;
}
