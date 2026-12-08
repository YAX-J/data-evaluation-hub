package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 按稳定错误模式汇总的难例簇。 */
@Data
@AllArgsConstructor
public class BadcaseClusterVO {

    /** 稳定错误标签。 */
    private final String category;

    /** 簇说明。 */
    private final String label;

    /** 最新修订的难例行数。 */
    private final long count;
}
