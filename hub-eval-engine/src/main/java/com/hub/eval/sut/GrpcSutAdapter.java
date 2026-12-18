package com.hub.eval.sut;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.DescriptorProtos.FileDescriptorSet;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Struct;
import com.google.protobuf.util.JsonFormat;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.exception.SutInvocationException;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.scheduler.InferenceRateLimiter;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 使用受控 protobuf 描述和 JSON 映射执行通用一元 gRPC 推理。 */
@Component
@RequiredArgsConstructor
public class GrpcSutAdapter extends AbstractSutAdapter {

    /** 鉴权元数据使用固定名称。 */
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    /** 出站网络策略。 */
    private final SutEndpointPolicy policy;

    /** JSON 编解码。 */
    private final ObjectMapper json;

    /** 每次实际请求的项目级限流。 */
    private final Optional<InferenceRateLimiter> rateLimiter;

    /** {@inheritDoc} */
    @Override
    public String type() {
        return "grpc";
    }

    /** {@inheritDoc} */
    @Override
    Map<String, Object> configProperties() {
        var properties = new LinkedHashMap<>(LimitedJsonPath.MAPPING_SCHEMA);
        properties.put("method", Map.of("type", "string"));
        properties.put("descriptorSet", Map.of("type", "string", "maxLength", 65536));
        return properties;
    }

    /** {@inheritDoc} */
    @Override
    void validate(Map<String, Object> config) {
        super.validate(config);
        validateMapping(config);
        method(config);
    }

    /** {@inheritDoc} */
    @Override
    public PredictionResult predict(DataSample sample, SutConfig config, Supplier<byte[]> credential) {
        long started = System.nanoTime();
        return SutCalls.retry(() -> invoke(sample, config, credential, started));
    }

    /**
     * 连接已校验的地址，用真实主机名校验 TLS 证书。
     *
     * @param sample 输入样本。
     * @param config 登记配置。
     * @param credential 延迟凭证。
     * @param started 调用开始时刻。
     * @return 标准结果。
     */
    private PredictionResult invoke(DataSample sample, SutConfig config, Supplier<byte[]> credential, long started) {
        var endpoint = config.getEndpoint();
        policy.requireCredentialDestination(config);
        var addresses = policy.resolve(endpoint, true, config.getCredentialRef() != null);
        var builder = NettyChannelBuilder.forAddress(new InetSocketAddress(addresses.getFirst(), policy.port(endpoint)))
                .overrideAuthority(endpoint.getHost())
                .proxyDetector(address -> null)
                .maxInboundMessageSize(SutHttpTransport.MAX_BYTES)
                .disableRetry();
        if (endpoint.getScheme().equalsIgnoreCase("grpc")) {
            builder.usePlaintext();
        }

        var channel = builder.build();
        byte[] secret = null;
        try {
            var method = method(config.getParameters());
            var request = DynamicMessage.newBuilder(((ProtobufMarshaller) method.getRequestMarshaller()).descriptor);
            var value = LimitedJsonPath.request(sample.getPayload(), config.getParameters());
            JsonFormat.parser().merge(json.writeValueAsString(value), request);
            if (request.build().getSerializedSize() > SutHttpTransport.MAX_BYTES) {
                throw SutCalls.failure("SUT_INVALID_INPUT");
            }

            var headers = new Metadata();
            rateLimiter.ifPresent(limiter -> limiter.acquire(config.getProjectId(), config.getTargetId()));
            if (config.getCredentialRef() != null) {
                secret = credential.get();
                headers.put(AUTHORIZATION, "Bearer " + SutHttpTransport.bearer(secret));
            }
            var call = MetadataUtils.newAttachHeadersInterceptor(headers)
                    .interceptCall(method, io.grpc.CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), channel);
            var reply = ClientCalls.blockingUnaryCall(call, request.build());
            String response = JsonFormat.printer().print(reply);
            SutHttpTransport.rejectEcho(response, secret);
            var body = json.readValue(response, HttpRestSutAdapter.OBJECT);
            return PredictionResult.builder()
                    .sampleId(sample.getSampleId())
                    .sutVersion(config.getSutVersion())
                    .latencyMs(elapsed(started))
                    .output(LimitedJsonPath.object(body, text(config.getParameters(), "responsePath")))
                    .trace(List.of())
                    .build();
        } catch (StatusRuntimeException exception) {
            throw SutCalls.failure(switch (exception.getStatus().getCode()) {
                case RESOURCE_EXHAUSTED -> "SUT_RATE_LIMITED";
                case UNAVAILABLE -> "SUT_UNAVAILABLE";
                default -> "SUT_GRPC_ERROR";
            });
        } catch (SutInvocationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw SutCalls.failure("SUT_TRANSPORT_OR_FORMAT_ERROR");
        } finally {
            channel.shutdownNow();
            if (secret != null) {
                Arrays.fill(secret, (byte) 0);
            }
        }
    }

    /**
     * 根据完整方法名解析协议；无描述时采用双方约定的 Struct 请求和响应。
     *
     * @param config 已登记非秘密参数。
     * @return 哈希固定的调用方法。
     */
    private MethodDescriptor<DynamicMessage, DynamicMessage> method(Map<String, Object> config) {
        String name = text(config, "method");
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_.]*/[A-Za-z_][A-Za-z0-9_]*")) {
            throw invalid();
        }

        Descriptor request = Struct.getDescriptor();
        Descriptor response = request;
        if (config.containsKey("descriptorSet")) {
            if (!(config.get("descriptorSet") instanceof String encoded) || encoded.length() > 65536) {
                throw invalid();
            }
            try {
                var parts = name.split("/");
                var files = FileDescriptorSet.parseFrom(Base64.getDecoder().decode(encoded));
                Map<String, FileDescriptor> resolved = new HashMap<>();
                for (var file : files.getFileList()) {
                    var dependencies = new ArrayList<FileDescriptor>();
                    for (String dependency : file.getDependencyList()) {
                        dependencies.add(java.util.Objects.requireNonNull(resolved.get(dependency)));
                    }
                    resolved.put(file.getName(), FileDescriptor.buildFrom(file, dependencies.toArray(FileDescriptor[]::new)));
                }
                var method = resolved.values().stream().flatMap(file -> file.getServices().stream())
                        .filter(service -> service.getFullName().equals(parts[0]))
                        .findFirst().orElseThrow().findMethodByName(parts[1]);
                if (method.isClientStreaming() || method.isServerStreaming()) {
                    throw invalid();
                }
                request = method.getInputType();
                response = method.getOutputType();
            } catch (Exception exception) {
                throw invalid();
            }
        }
        return MethodDescriptor.<DynamicMessage, DynamicMessage>newBuilder()
                .setFullMethodName(name)
                .setType(MethodDescriptor.MethodType.UNARY)
                .setRequestMarshaller(new ProtobufMarshaller(request))
                .setResponseMarshaller(new ProtobufMarshaller(response))
                .build();
    }

    /** 按服务描述解码动态 protobuf 消息。 */
    @RequiredArgsConstructor
    private static final class ProtobufMarshaller implements MethodDescriptor.Marshaller<DynamicMessage> {

        /** 已绑定的 protobuf 类型。 */
        private final Descriptor descriptor;

        /** {@inheritDoc} */
        @Override
        public InputStream stream(DynamicMessage value) {
            return value.toByteString().newInput();
        }

        /** {@inheritDoc} */
        @Override
        public DynamicMessage parse(InputStream source) {
            try {
                return DynamicMessage.parseFrom(descriptor, source);
            } catch (java.io.IOException exception) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }
        }
    }
}
