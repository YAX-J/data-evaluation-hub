package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 文本和对话规整参数。 */
@Data
@NoArgsConstructor
public class TextNormalizeConfig {

    /** 要规整的文本字段。 */
    @Size(min = 1, max = 128)
    private String textField = "prompt";

    /** 标准消息数组字段。 */
    @Size(min = 1, max = 128)
    private String messagesField = "messages";

    /** 繁简模式。 */
    @Pattern(regexp = "KEEP|SIMPLIFIED|TRADITIONAL")
    private String script = "KEEP";

    /** 是否移除显示标记。 */
    private boolean stripMarkup = true;
}
