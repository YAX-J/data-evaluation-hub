package com.hub.core.vo.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 分支或不可改指向标签的视图。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetRefVO {

    /** 引用名称。 */
    private String name;

    /** BRANCH 或 TAG。 */
    private String kind;

    /** 版本标识。 */
    private String versionId;
}
