package com.hub.core.bo.pipeline;

import com.hub.core.model.DataSample;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 有界批次的去重选择结果，不保存任何数据库访问行为。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineBatchSelection {

    /** 当前边界首次出现且未冲突的样本。 */
    private List<DataSample> samples;

    /** 本批次需要原子提交的轻量身份摘要。 */
    private Map<String, String> markers;
}
