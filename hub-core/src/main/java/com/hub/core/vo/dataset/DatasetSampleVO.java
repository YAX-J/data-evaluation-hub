package com.hub.core.vo.dataset;

import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 单条样本预览，权限检查后从私有分片读取。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetSampleVO {

    /** 样本稳定标识。 */
    private String id;

    /** 模态。 */
    private Modality modality;

    /** 分区。 */
    private DataSplit split;

    /** 样本载荷。 */
    private Map<String, Object> payload;

    /** 样本标签。 */
    private List<String> tags;
}
