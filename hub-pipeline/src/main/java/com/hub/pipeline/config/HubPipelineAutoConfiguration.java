package com.hub.pipeline.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.hub.pipeline.contract.DataContractService;
import com.hub.pipeline.contract.DataSampleService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** 流水线自动配置，注册样本和字段映射服务，并配置 JSON 小数精度。 */
@AutoConfiguration
@Import({DataContractService.class, DataSampleService.class})
public class HubPipelineAutoConfiguration {

    /**
     * 为业务容器中的 JSON 映射器启用高精度十进制恢复，避免小数先转为 Double。
     *
     * @return 保留 JSON 小数精度的映射器定制配置。
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer hubPipelineDecimalPrecisionCustomizer() {
        return builder ->
                builder.featuresToEnable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }
}
