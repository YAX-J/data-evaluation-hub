package com.hub.clients.eval;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.gate.GateSummaryVO;
import com.hub.core.vo.system.ServiceHealthVO;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/** 评测服务的远程调用契约，不引用指标或门禁实现。 */
@FeignClient(
        name = "hub-eval-engine",
        contextId = "hubEvaluationClient",
        url = "${hub.services.eval-engine-url:}")
public interface EvaluationClient {

    /**
     * 读取执行服务实际部署的插件声明。
     *
     * @param token 受控服务凭证。
     * @return 真实目录，异常由调用方处理。
     */
    @GetMapping("/internal/v1/plugins")
    List<PluginDescriptor> plugins(@RequestHeader("X-Hub-Service-Token") String token);

    /**
     * 通过项目读取接口获取评测引擎拥有的父级运行，沿用原会话重新授权。
     *
     * @param projectId 项目。
     * @param cookie 用户原会话 Cookie。
     * @param pageSize 最新运行的最大条数。
     * @return 按时间排列的父级运行与实际进度。
     */
    @GetMapping("/api/v1/projects/{projectId}/evaluations")
    PageVO<EvalRunVO> recentRuns(
            @PathVariable("projectId") String projectId,
            @RequestHeader("Cookie") String cookie,
            @RequestParam("pageSize") int pageSize);

    /**
     * 以原会话读取同项目门禁判定计数。
     *
     * @param projectId 项目。
     * @param cookie 用户会话。
     * @return 近 14 天判定汇总。
     */
    @GetMapping("/api/v1/projects/{projectId}/gate-results/summary")
    GateSummaryVO gateSummary(@PathVariable("projectId") String projectId, @RequestHeader("Cookie") String cookie);

    /**
     * 查询评测服务实例的实际存活状态。
     *
     * @return 远程服务的探活响应，调用失败时向调用方传播异常。
     */
    @GetMapping("/actuator/health")
    ServiceHealthVO health();

    /**
     * 以原用户会话查询当前项目待投递修订数。
     *
     * @param projectId 项目。
     * @param cookie 管理员会话。
     * @return 当前积压数。
     */
    @GetMapping("/api/v1/projects/{projectId}/evaluations/operations/backlog")
    Long pendingAnalytics(@PathVariable("projectId") String projectId, @RequestHeader("Cookie") String cookie);
}
