package com.hub.eval.sut;

import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.sut.SutConnectionVO;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** 在登记和每次建立下游连接前检查地址，连接只能使用本次核验过的 DNS 结果。 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(SutExecutionProperties.class)
public class SutEndpointPolicy {

    /** 评测服务部署侧配置。 */
    private final SutExecutionProperties properties;

    /**
     * 校验协议、地址和凭证传输要求，返回用于建立连接的已解析地址。
     *
     * @param endpoint 调用地址。
     * @param grpc 是否使用 gRPC。
     * @param credential 是否附加凭证。
     * @return 本次检查通过的全部地址。
     */
    public List<InetAddress> resolve(URI endpoint, boolean grpc, boolean credential) {
        if (endpoint == null || endpoint.getScheme() == null || endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || endpoint.getFragment() != null || endpoint.getRawQuery() != null
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535
                || (grpc && !Set.of("", "/").contains(endpoint.getRawPath()))) {
            throw forbidden();
        }

        String scheme = endpoint.getScheme().toLowerCase(Locale.ROOT);
        String host = endpoint.getHost().toLowerCase(Locale.ROOT);
        boolean tls = scheme.equals(grpc ? "grpcs" : "https");
        String origin = scheme + "://" + host + ":" + port(endpoint);
        boolean allowPrivate = properties.getPrivateOrigins().contains(origin);
        if (!tls && (!scheme.equals(grpc ? "grpc" : "http") || !allowPrivate || credential)) {
            throw forbidden();
        }
        if (host.endsWith(".") || host.contains("%") || host.equals("metadata.google.internal")) {
            throw forbidden();
        }

        try {
            var addresses = Arrays.asList(InetAddress.getAllByName(host));
            if (addresses.isEmpty() || addresses.stream().anyMatch(address -> denied(address, allowPrivate))) {
                throw forbidden();
            }
            return List.copyOf(addresses);
        } catch (UnknownHostException exception) {
            throw forbidden();
        }
    }

    /**
     * 取得连接端口。
     *
     * @param endpoint 调用地址。
     * @return 显式端口或协议默认值。
     */
    public int port(URI endpoint) {
        if (endpoint.getPort() != -1) {
            return endpoint.getPort();
        }
        return switch (endpoint.getScheme().toLowerCase(Locale.ROOT)) {
            case "https", "grpcs" -> 443;
            default -> 80;
        };
    }

    /**
     * 验证本项目凭证只能发送给管理员绑定的一个 TLS 服务。
     *
     * @param config 项目调用配置。
     */
    public void requireCredentialDestination(SutConfig config) {
        if (config.getCredentialRef() == null) {
            return;
        }
        var endpoint = config.getEndpoint();
        if (endpoint == null || endpoint.getScheme() == null || endpoint.getHost() == null) {
            throw forbidden();
        }
        String origin = endpoint.getScheme().toLowerCase(Locale.ROOT)
                + "://" + endpoint.getHost().toLowerCase(Locale.ROOT) + ":" + port(endpoint);
        if (!origin.equals(properties.getCredentialOrigins().get(config.getCredentialRef()))) {
            throw forbidden();
        }
    }

    /**
     * 探测登记服务的 TCP 或 TLS 连接，保留主机证书校验。
     *
     * @param config 已登记调用配置。
     * @param grpc 是否使用 gRPC。
     * @return 安全连接状态和耗时。
     */
    public SutConnectionVO probe(SutConfig config, boolean grpc) {
        long started = System.nanoTime();
        var endpoint = config.getEndpoint();
        var address = resolve(endpoint, grpc, config.getCredentialRef() != null).getFirst();
        boolean tls = Set.of("https", "grpcs").contains(endpoint.getScheme().toLowerCase(Locale.ROOT));
        try (var socket = new Socket(Proxy.NO_PROXY)) {
            socket.connect(new InetSocketAddress(address, port(endpoint)), 3000);
            socket.setSoTimeout(3000);
            if (tls) {
                var factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                try (var secure = (SSLSocket) factory.createSocket(socket, endpoint.getHost(), port(endpoint), true)) {
                    var parameters = secure.getSSLParameters();
                    parameters.setEndpointIdentificationAlgorithm("HTTPS");
                    secure.setSSLParameters(parameters);
                    secure.startHandshake();
                }
            }
            return new SutConnectionVO(true, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    tls ? "TLS 握手成功" : "TCP 连接成功");
        } catch (IOException exception) {
            return new SutConnectionVO(false, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    "连接未建立");
        }
    }

    /**
     * 拒绝保留地址，私网和回环仅允许管理员明确登记的服务。
     *
     * @param address 实际连接地址。
     * @param allowPrivate 是否允许访问服务私网。
     * @return 是否拒绝连接。
     */
    private boolean denied(InetAddress address, boolean allowPrivate) {
        byte[] bytes = address.getAddress();
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);

        if (address.isAnyLocalAddress() || address.isMulticastAddress() || address.isLinkLocalAddress()) {
            return true;
        }
        if (bytes.length == 4) {
            boolean reserved = first == 0 || first >= 224
                    || (first == 100 && second >= 64 && second <= 127)
                    || (first == 198 && (second == 18 || second == 19))
                    || address.getHostAddress().equals("168.63.129.16");
            return reserved || (!allowPrivate && (address.isLoopbackAddress() || address.isSiteLocalAddress()));
        }
        boolean uniqueLocal = (first & 254) == 252;
        boolean global = (first & 224) == 32;
        boolean tunnel = (first == 32 && second == 2)
                || (first == 32 && second == 1 && bytes[2] == 0 && bytes[3] == 0);
        return tunnel || (!global && !(allowPrivate && (uniqueLocal || address.isLoopbackAddress())));
    }

    /**
     * 创建固定安全文案。
     *
     * @return 拒绝访问异常。
     */
    private HubException forbidden() {
        return new HubException(ErrorCode.INVALID_ARGUMENT, "被测服务地址不符合出站访问策略");
    }
}
