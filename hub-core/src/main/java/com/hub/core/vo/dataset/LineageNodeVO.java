package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;

/** 授权项目内的血缘节点。 */
@Data
public final class LineageNodeVO {

    /** 版本标识。 */
    private final String id;

    /** 数据集和版本名称。 */
    private final String label;

    /** 节点类型 VERSION。 */
    private final String type;

    /**
     * 构建授权项目内的血缘节点。
     *
     * @param id 版本标识。
     * @param label 数据集和版本名称。
     * @param type 节点类型 VERSION。
     */
    @Builder
    @JsonCreator
    public LineageNodeVO(
            @JsonProperty("id") String id,
            @JsonProperty("label") String label,
            @JsonProperty("type") String type) {
        this.id = id;
        this.label = label;
        this.type = type;
    }
}
