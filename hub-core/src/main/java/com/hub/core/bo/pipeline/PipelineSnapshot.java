package com.hub.core.bo.pipeline;

import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.vo.registry.PluginVO;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 加工运行快照数据载体，序列化后由数据库保护不可修改。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineSnapshot {

    /** 提交时冻结的图与修订号。 */
    private PipelineWriteRequest definition;

    /** 按节点标识冻结的已登记部署契约。 */
    private Map<String, PluginVO> plugins;
}
