package com.hub.core.vo.common;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 稳定排序的分页响应。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PageVO<T> {

    /** 本页结果。 */
    private List<T> items;

    /** 符合条件的总数。 */
    private long total;

    /** 从一开始的页码。 */
    private int page;

    /** 每页结果数。 */
    private int pageSize;
}
