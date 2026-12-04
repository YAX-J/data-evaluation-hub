package com.hub.eval.analytics;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 评测明细分析库的 HTTP 连接参数，独立于元数据 PostgreSQL 数据源。 */
@Data
@Validated
@ConfigurationProperties(prefix = "hub.analytics")
public class ClickHouseProperties {

    /** ClickHouse HTTP 或 HTTPS API 地址，不能填写原生 TCP 端口地址。 */
    @NotNull
    private URI endpoint;

    /** 当前评测服务拥有的数据库名称。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z_][A-Za-z0-9_]*")
    private String database = "hub_eval";

    /** 当前评测服务的专用数据库用户。 */
    @NotBlank
    private String username;

    /** 从环境注入的连接密码，不参与字符串输出。 */
    @NotBlank
    @ToString.Exclude
    private String password;

    /**
     * 限定 HTTP 协议，并禁止地址内嵌凭证、查询参数或片段。
     *
     * @return 地址为空或符合约束时为真，空值另由 NotNull 检查。
     */
    @AssertTrue(
            message = "ClickHouse endpoint must use HTTP(S) without credentials, query or fragment")
    public boolean isEndpointValid() {
        return endpoint == null
                || (("http".equalsIgnoreCase(endpoint.getScheme())
                                || "https".equalsIgnoreCase(endpoint.getScheme()))
                        && endpoint.getHost() != null
                        && endpoint.getRawUserInfo() == null
                        && endpoint.getRawQuery() == null
                        && endpoint.getRawFragment() == null);
    }
}
