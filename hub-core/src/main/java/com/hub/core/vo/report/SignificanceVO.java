package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 配对检验结果。 */
@Data
@AllArgsConstructor
public class SignificanceVO {

    /** 检验方法。 */
    private String testMethod;

    /** 双侧显著性概率。 */
    private Double pValue;
}
