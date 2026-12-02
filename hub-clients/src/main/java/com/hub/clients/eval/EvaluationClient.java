package com.hub.clients.eval;

import com.hub.core.vo.system.ServiceHealthVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;

/** 评测服务的远程调用契约，不引用指标或门禁实现。 */
@FeignClient(name = "hub-eval-engine", contextId = "hubEvaluationClient", url = "${hub.services.eval-engine-url:}")
public interface EvaluationClient {

    /**
     * 查询评测服务实例的实际存活状态。
     *
     * @return 远程服务的探活响应，调用失败时向调用方传播异常。
     */
    @GetMapping("/actuator/health")
    ServiceHealthVO health();
}
