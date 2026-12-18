package com.hub.core.dto.gate;

import com.hub.core.enums.BaselineMode;
import com.hub.core.enums.BaselineMissingBehavior;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 创建或更新项目门禁策略。 */
@Data
public class GateConfigurationRequest {

    /** 可读策略名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 与策略永久绑定的固定套件。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String suiteId;

    /** 当前同套件的固定基线任务。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String baselineTaskId;

    /** 基线任务有多个 SUT 时选择的固定版本。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String baselineSutId;

    /** 无可用基线时的判定行为。 */
    @NotNull
    private BaselineMissingBehavior baselineMissingBehavior = BaselineMissingBehavior.BLOCK;

    /** 顺序固定的规则列表。 */
    @NotEmpty
    @Size(max = 30)
    private List<@Valid @NotNull GateRuleConfig> rules;

    /** 策略是否接受新的执行。 */
    private boolean enabled = true;

    /** 基线选择方式，兼容旧策略。 */
    @NotNull
    private BaselineMode baselineMode = BaselineMode.STATIC_TASK;
}
