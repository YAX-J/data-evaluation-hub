package com.hub.pipeline.service.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 有界运行元数据与快照编解码，不在核心契约中放置业务实现。 */
@Component
public class PipelineJson {

    /** 从 Boot 继承 Java 时间模块，并排序 Map 键生成稳定摘要。 */
    private final ObjectMapper mapper;

    /**
     * 复制容器编码器，避免修改全局序列化设置。
     *
     * @param source 容器内标准编码器。
     */
    public PipelineJson(ObjectMapper source) {
        this.mapper = source.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    /**
     * 编码最多二百五十六 KiB 的固定元数据，不接受深层或秘密字段。
     *
     * @param value 受控定义或检查点。
     * @return 稳定 JSON 文本。
     */
    public String encode(Object value) {
        try {
            var tree = mapper.valueToTree(value);
            inspect(tree, 0);
            var bytes = mapper.writeValueAsBytes(tree);

            if (bytes.length > 262144) {
                throw new IllegalArgumentException();
            }

            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "流水线定义或检查点超出受控边界");
        }
    }

    /**
     * 恢复固定类型的数据库元数据，禁止按输入指定 Java 类型。
     *
     * @param value 已持久化 JSON。
     * @param type 显式契约类型。
     * @param <T> 契约类型。
     * @return 恢复后的数据载体。
     */
    public <T> T read(String value, Class<T> type) {
        try {
            if (value == null || value.length() > 262144) {
                throw new IllegalArgumentException();
            }
            return mapper.readValue(value, type);
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "流水线快照或检查点无法恢复");
        }
    }

    /**
     * 对已规范化的提交或快照生成确定性摘要。
     *
     * @param value 受控数据。
     * @return SHA-256 小写十六进制。
     */
    public String hash(Object value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(encode(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    /**
     * 限制元数据深度与原始凭证字段，不能将凭证保存到图或断点。
     *
     * @param node 当前 JSON 节点。
     * @param depth 当前深度。
     */
    private void inspect(JsonNode node, int depth) {
        if (depth > 32) {
            throw new IllegalArgumentException();
        }
        if (node.isObject()) {
            var names = node.fieldNames();
            while (names.hasNext()) {
                var name = names.next();

                if (Set.of(
                                "secret",
                                "password",
                                "token",
                                "apikey",
                                "api_key",
                                "authorization",
                                "cookie",
                                "ciphertext",
                                "leasetoken")
                        .contains(name.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException();
                }
                inspect(node.get(name), depth + 1);
            }
        } else if (node.isArray()) {
            node.forEach(value -> inspect(value, depth + 1));
        }
    }
}
