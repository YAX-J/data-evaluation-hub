package com.hub.core.vo.system;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 服务探活响应的最小共享视图；不等同于前端平台健康聚合契约。 */
@Data
public final class ServiceHealthVO {

    /** Actuator 返回的真实服务状态，如 UP、DOWN 或 OUT_OF_SERVICE。 */
    @NotBlank
    private final String status;

    /**
     * 恢复远程探活响应，只检查状态字段的基本约束。
     *
     * @param status 非空白的服务状态。
     */
    @JsonCreator
    public ServiceHealthVO(@JsonProperty("status") String status) {
        this.status = ContractChecks.text(status, "status");
    }
}
