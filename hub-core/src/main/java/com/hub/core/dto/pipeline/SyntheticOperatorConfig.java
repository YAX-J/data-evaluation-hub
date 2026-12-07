package com.hub.core.dto.pipeline;

import com.hub.core.contract.DataContract;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 合成与预标注的冻结配置，只接受部署引用及声明式字段映射。 */
@Data
@NoArgsConstructor
public class SyntheticOperatorConfig {

    /** 项目可用的固定模型标识。 */
    @NotBlank
    @Size(max = 128)
    private String modelRef;

    /** 部署端授权的凭证别名。 */
    @NotBlank
    @Size(max = 128)
    private String credentialRef;

    /** 种子或待标注文本文段。 */
    @Size(min = 1, max = 128)
    private String textField = "prompt";

    /** RAG 切片字段。 */
    @Size(min = 1, max = 128)
    private String contextField = "context";

    /** 同一输入中已审查的历史难例模式字段。 */
    @Size(min = 1, max = 128)
    private String badcaseField = "badcase";

    /** 每条种子生成条数。 */
    @Min(1)
    @Max(3)
    private int count = 1;

    /** RAG 的单跳或多跳设置。 */
    @Min(1)
    @Max(2)
    private int hops = 1;

    /** 预标注受控标签集合。 */
    @Size(max = 32)
    private List<String> labels = List.of();

    /** 高置信阈值百分比。 */
    @Min(1)
    @Max(100)
    private int confidencePercent = 85;

    /** 对标准输出进一步校验的可选目标契约。 */
    @Valid
    private DataContract outputContract;
}
