package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetRefEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_refs", autoResultMap = true)
public class DatasetRefEntity {

    /** 项目隔离标识。 */
    private String projectId;

    /** 当前项目拥有的数据集标识。 */
    private String datasetId;

    /** 资产、分支或标签的显示名称。 */
    @TableId(value = "name", type = IdType.INPUT)
    private String name;

    /** 分支或标签的受控类型名称。 */
    private String kind;

    /** 当前项目中的固定版本标识。 */
    private String versionId;
}
