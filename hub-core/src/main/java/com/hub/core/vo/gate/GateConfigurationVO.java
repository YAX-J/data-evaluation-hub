package com.hub.core.vo.gate;

import com.hub.core.enums.BaselineMode;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.enums.BaselineMissingBehavior;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.Data;

/** 策略分页及详情使用的当前配置。 */
@Data
@RequiredArgsConstructor
public class GateConfigurationVO {

    /** 策略标识。 */
    private final String id;
    /** 可读名称。 */
    private final String name;
    /** 固定套件。 */
    private final String suiteId;
    /** 基线评测。 */
    private final String baselineTaskId;
    /** 基线被测版本。 */
    private final String baselineSutId;
    /** 缺失基线行为。 */
    private final BaselineMissingBehavior baselineMissingBehavior;
    /** 顺序固定的规则。 */
    private final List<GateRuleConfig> rules;
    /** 是否接受执行。 */
    private final boolean enabled;
    /** 策略最后修改时间。 */
    private final OffsetDateTime updatedAt;

    /** 基线选择方式，兼容旧策略。 */
    private BaselineMode baselineMode = BaselineMode.STATIC_TASK;
}
