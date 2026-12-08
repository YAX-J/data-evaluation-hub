package com.hub.controlplane.config;

import com.hub.controlplane.service.dataset.DatasetVersionService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;

/** 控制面自动配置，注册版本元数据校验服务，供业务应用装配。 */
@AutoConfiguration
@Import(DatasetVersionService.class)
public class HubControlPlaneAutoConfiguration {}
