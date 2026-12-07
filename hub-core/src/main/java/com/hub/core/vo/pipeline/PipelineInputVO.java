package com.hub.core.vo.pipeline;

import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.vo.dataset.DatasetVersionVO;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线 Worker 经过当前任务权限与租约校验后的输入目录。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineInputVO {

    /** 输入数据集标识。 */
    private String datasetId;

    /** 已发布且不可变的输入快照。 */
    private DatasetVersionVO version;

    /** 整个输入唯一分区。 */
    private DataSplit split;

    /** 冻结输入模态。 */
    private Modality modality;

    /** 受保护的实际对象桶名，不包含访问凭证。 */
    private String bucket;

    /** 新版本受控输出前缀。 */
    private String outputPrefix;

    /** 只读输入的精确分片目录。 */
    private List<DatasetShard> shards;
}
