package com.hub.controlplane.config;

import com.hub.controlplane.dataset.DatasetVersionService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;

@AutoConfiguration
@Import(DatasetVersionService.class)
public class HubControlPlaneAutoConfiguration {}
