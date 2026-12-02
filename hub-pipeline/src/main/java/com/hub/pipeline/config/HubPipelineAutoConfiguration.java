package com.hub.pipeline.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.hub.pipeline.contract.DataContractService;
import com.hub.pipeline.contract.DataSampleService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Registers pipeline services even when an application's component scan is in another module. */
@AutoConfiguration
@Import({DataContractService.class, DataSampleService.class})
public class HubPipelineAutoConfiguration {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer hubPipelineDecimalPrecisionCustomizer() {
        return builder -> builder.featuresToEnable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }
}
