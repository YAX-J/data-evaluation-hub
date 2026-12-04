package com.hub.pipeline.registry;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import java.util.List;
import java.util.Map;

/** 仅供隔离浏览器验收的实际 SPI 元信息提供者，不进入生产 JAR。 需显式打入测试 provider JAR 才会被目录发现；不提供业务加工实现。 */
public class BrowserFixtureOperator implements RowOperator, PluginDescriptorProvider {

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "test.browser.fixture";
    }

    /** {@inheritDoc} */
    @Override
    public String version() {
        return "1";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(
                id(),
                version(),
                "浏览器验收算子",
                "仅在隔离验收环境部署，不用于业务任务",
                PluginKind.OPERATOR,
                PluginCapability.ROW,
                Map.of(
                        "type",
                        "object",
                        "properties",
                        Map.of("limit", Map.of("type", "integer", "minimum", 1, "maximum", 100)),
                        "required",
                        List.of("limit"),
                        "additionalProperties",
                        false));
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(DataSample sample, PipelineContext context) {
        throw new UnsupportedOperationException("测试 provider 仅供目录与表单验收");
    }
}
