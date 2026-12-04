package com.hub.clients.pipeline;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.vo.system.ServiceHealthVO;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/** 数据加工服务的远程调用契约，不引用加工引擎内部实现。 */
@FeignClient(
        name = "hub-pipeline",
        contextId = "hubPipelineClient",
        url = "${hub.services.pipeline-url:}")
public interface PipelineClient {

    /**
     * 读取执行服务实际部署的插件声明。
     *
     * @param token 受控服务凭证。
     * @return 真实目录，异常由调用方处理。
     */
    @GetMapping("/internal/v1/plugins")
    List<PluginDescriptor> plugins(@RequestHeader("X-Hub-Service-Token") String token);

    /**
     * 查询加工服务实例的实际存活状态。
     *
     * @return 远程服务的探活响应，调用失败时向调用方传播异常。
     */
    @GetMapping("/actuator/health")
    ServiceHealthVO health();
}
