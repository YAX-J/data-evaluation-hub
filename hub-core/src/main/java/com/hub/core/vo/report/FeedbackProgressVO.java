package com.hub.core.vo.report;

import com.hub.core.enums.TaskStatus;
import java.util.List;
import lombok.Data;

/** 源评测单条样本最近一次回流的真实导入、治理和复评结果。 */
@Data
public class FeedbackProgressVO {

    /** 原样本标识。 */
    private String sampleId;

    /** 回流目标数据集。 */
    private String datasetId;

    /** 回流版本。 */
    private String versionId;

    /** 不可变版本名。 */
    private String version;

    /** 实际导入任务。 */
    private String importTaskId;

    /** 导入当前状态。 */
    private TaskStatus importStatus;

    /** 安全失败原因码。 */
    private String error;

    /** 草稿或已发布。 */
    private String versionStatus;

    /** 评测侧补充的最近同版本全量成功复评。 */
    private List<FeedbackRetestVO> retests = List.of();
}
