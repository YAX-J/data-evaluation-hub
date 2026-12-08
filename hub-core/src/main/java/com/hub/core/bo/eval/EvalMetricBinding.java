package com.hub.core.bo.eval;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 套件冻结的评判器，项目登记标识与运行时标识分别记录。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EvalMetricBinding {

    /** 用户提交的项目登记或运行时标识。 */
    private String reference;

    /** 固定运行时标识。 */
    private String id;

    /** 固定插件版本。 */
    private String version;

    /** 此评判器的冻结执行参数。 */
    private Map<String, Object> parameters;
}
