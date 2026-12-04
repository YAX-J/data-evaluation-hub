package com.hub.core.vo.credential;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 托管配置可用状态，不返回密钥。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class VaultStatusVO {
    /** 是否启用。 */

    private boolean enabled;
    /** 活动密钥是否可用。 */

    private boolean available;
}
