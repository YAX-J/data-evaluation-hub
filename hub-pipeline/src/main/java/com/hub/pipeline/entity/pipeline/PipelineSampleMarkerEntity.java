package com.hub.pipeline.entity.pipeline;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 当前节点的有界去重目录查询实体，不携带样本正文。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "pipeline_node_samples", autoResultMap = true)
public class PipelineSampleMarkerEntity {

    /** 节点内稳定样本标识。 */
    @TableId(value = "sample_id", type = IdType.INPUT)
    private String sampleId;

    /** 同身份样本的稳定内容摘要，冲突时拒绝合并。 */
    private String contentHash;
}
