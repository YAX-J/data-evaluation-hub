package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/** 授权项目内的完整版本血缘边。 */
@Data
public final class LineageEdgeVO {

    /** 边标识。 */
    private final String id;

    /** 父版本。 */
    private final String source;

    /** 子版本。 */
    private final String target;

    /** 操作及版本。 */
    private final String operation;

    /** 来源运行标识。 */
    private final String runId;

    /** 评测回流记录的错误标签。 */
    private final List<String> errorTags;

    /**
     * 构建授权项目内的完整版本血缘边。
     *
     * @param id 边标识。
     * @param source 父版本。
     * @param target 子版本。
     * @param operation 操作及版本。
     * @param runId 来源运行标识。
     */
    public LineageEdgeVO(
            @JsonProperty("id") String id,
            @JsonProperty("source") String source,
            @JsonProperty("target") String target,
            @JsonProperty("operation") String operation,
            @JsonProperty("runId") String runId) {
        this(id, source, target, operation, runId, List.of());
    }

    /**
     * 创建带错误归因的不可变血缘边。
     *
     * @param id 边标识。
     * @param source 父版本。
     * @param target 子版本。
     * @param operation 操作版本。
     * @param runId 来源运行标识。
     * @param errorTags 安全归因标签。
     */
    @Builder
    @JsonCreator
    public LineageEdgeVO(
            @JsonProperty("id") String id, @JsonProperty("source") String source,
            @JsonProperty("target") String target, @JsonProperty("operation") String operation,
            @JsonProperty("runId") String runId, @JsonProperty("errorTags") List<String> errorTags) {
        this.id = id;
        this.source = source;
        this.target = target;
        this.operation = operation;
        this.runId = runId;
        this.errorTags = errorTags == null ? List.of() : List.copyOf(errorTags);
    }
}
