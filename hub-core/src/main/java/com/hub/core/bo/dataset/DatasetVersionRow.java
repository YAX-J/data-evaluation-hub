package com.hub.core.bo.dataset;

import com.hub.core.enums.Modality;
import com.hub.core.vo.dataset.DatasetVersionVO;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 控制面版本持久化数据载体，不执行授权和发布规则。 */
@Data
@AllArgsConstructor
public class DatasetVersionRow {

    /** 对外版本元数据。 */
    private DatasetVersionVO view;

    /** 所属项目。 */
    private String projectId;

    /** 所属数据集。 */
    private String datasetId;

    /** 数据集模态。 */
    private Modality modality;

    /** 绑定的真实导入任务。 */
    private String importTaskId;

    /** 冻结存储定位。 */
    private String storageUri;
}
