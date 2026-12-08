package com.hub.gateway.filter;

import java.util.UUID;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** 生成入口请求标识，并移除外部可伪造的内部身份头；业务服务仍须独立鉴权。 */
@Component
public class RequestTraceFilter implements GlobalFilter, Ordered {

    /**
     * 为上游请求和下游响应绑定同一个标识，保留 Cookie、CSRF 和幂等请求头。
     *
     * @param exchange 当前 HTTP 交换上下文。
     * @param chain 后续过滤器链。
     * @return 路由和响应处理完成的异步信号。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String requestId = UUID.randomUUID().toString();
        var request =
                exchange.getRequest()
                        .mutate()
                        .headers(
                                headers -> {
                                    headers.remove("X-User-Id");
                                    headers.remove("X-Project-Id");
                                    headers.remove("X-Roles");
                                    headers.remove("X-Internal-Token");
                                    headers.remove("X-Hub-Service");
                                    headers.remove("X-Hub-Service-Token");
                                    headers.set("X-Request-Id", requestId);
                                })
                        .build();
        exchange.getResponse().getHeaders().set("X-Request-Id", requestId);

        return chain.filter(exchange.mutate().request(request).build());
    }

    /**
     * 在执行路由转发之前清理身份头。
     *
     * @return 小于默认路由过滤器的执行顺序。
     */
    @Override
    public int getOrder() {
        return -100;
    }
}
