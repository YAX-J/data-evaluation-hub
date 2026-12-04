package com.hub.clients.config;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** 按需装配内部客户端；关闭时不会创建代理或强制要求服务发现环境。 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "hub.clients", name = "enabled", havingValue = "true")
@EnableFeignClients(
        clients = {ControlPlaneClient.class, PipelineClient.class, EvaluationClient.class})
public class HubClientsAutoConfiguration {}
