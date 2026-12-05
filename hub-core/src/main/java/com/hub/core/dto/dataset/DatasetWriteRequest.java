package com.hub.core.dto.dataset;

import com.hub.core.enums.Modality;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 创建私有数据集的请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetWriteRequest {

    /** 数据集名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 数据集说明。 */
    @NotNull
    @Size(max = 1000)
    private String description;

    /** 数据集模态。 */
    @NotNull
    private Modality modality;
}
