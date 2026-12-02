package com.hub.clients.controlplane;

import com.hub.core.vo.system.ServiceHealthVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;

/** 控制面内部客户端；按服务名发现实例，也可通过配置指定直连地址。 */
@FeignClient(name = "hub-control-plane", contextId = "hubControlPlaneClient",
        url = "${hub.services.control-plane-url:}")
public interface ControlPlaneClient {

    /**
     * 查询控制面实例的实际存活状态，不代表其下游业务任务全部可用。
     *
     * @return 远程服务的探活响应，调用失败时向调用方传播异常。
     */
    @GetMapping("/actuator/health")
    ServiceHealthVO health();
}
