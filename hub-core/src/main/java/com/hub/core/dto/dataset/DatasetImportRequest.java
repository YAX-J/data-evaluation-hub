package com.hub.core.dto.dataset;

import com.hub.core.contract.DataContract;
import com.hub.core.enums.DataSplit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 受控数据导入选项，输入文件另通过 multipart 上传。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetImportRequest {

    /** 新版本名称。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
    private String version;

    /** 默认目标分区。 */
    @NotNull
    private DataSplit split;

    /** 可选的已发布父版本。 */
    private String parentVersionId;

    /** 可选字段映射；为空时保留原始对象字段。 */
    @Valid
    private DataContract contract;
}
