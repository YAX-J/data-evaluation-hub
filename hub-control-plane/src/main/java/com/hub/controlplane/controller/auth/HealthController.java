package com.hub.controlplane.controller.auth;

import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.core.vo.system.HealthComponentVO;
import com.hub.core.vo.system.HealthSummaryVO;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 已认证控制台的健康聚合；未知状态保持 UNKNOWN，不伪造业务成功。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
public class HealthController {

    /** 当前真实账号。 */
    private final AccountService accounts;

    /** 当前实例真实 Actuator 状态。 */
    private final HealthEndpoint health;

    /** 可选内部加工客户端。 */
    private final ObjectProvider<PipelineClient> pipeline;

    /** 可选内部评测客户端。 */
    private final ObjectProvider<EvaluationClient> evaluation;

    /** 构建时生成的版本信息。 */
    private final ObjectProvider<BuildProperties> build;

    /**
     * 查询服务实际状态，依赖不可用时显示降级。
     *
     * @return 安全聚合视图。
     */
    @GetMapping("/api/v1/health")
    public HealthSummaryVO health() {
        accounts.current();
        var parts = new ArrayList<HealthComponentVO>();
        var controlPlane = check("control-plane", () -> health.health().getStatus().getCode());
        parts.add(controlPlane);
        var worker = pipeline.getIfAvailable();
        parts.add(
                worker == null
                        ? new HealthComponentVO("pipeline", "UNKNOWN", null)
                        : check("pipeline", () -> worker.health().getStatus()));
        var engine = evaluation.getIfAvailable();
        parts.add(
                engine == null
                        ? new HealthComponentVO("eval-engine", "UNKNOWN", null)
                        : check("eval-engine", () -> engine.health().getStatus()));
        // 控制面决定整体是否不可用，显式引用组件，避免依赖列表中的排列位置。
        String status;

        if (parts.stream().allMatch(component -> "UP".equals(component.getStatus()))) {
            status = "UP";
        } else if ("DOWN".equals(controlPlane.getStatus())) {
            status = "DOWN";
        } else {
            status = "DEGRADED";
        }

        var info = build.getIfAvailable();

        return new HealthSummaryVO(
                status, info == null ? "development" : info.getVersion(), List.copyOf(parts));
    }

    /**
     * 将实际探活转换为有限状态，不向浏览器传播异常正文。
     *
     * @param name 服务名称。
     * @param probe 实际探活调用。
     * @return 组件状态。
     */
    private HealthComponentVO check(String name, Supplier<String> probe) {
        try {
            String status = probe.get();
            return new HealthComponentVO(name, "UP".equals(status) ? "UP" : "DOWN", null);
        } catch (RuntimeException exception) {
            return new HealthComponentVO(name, "DOWN", null);
        }
    }
}
