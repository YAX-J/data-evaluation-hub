package com.hub.pipeline.operator;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** 处理算子共享的样本复制、字段和稳定摘要。 */
public final class OperatorValues {

    /** 独立配置解码器，不修改应用全局 Jackson 设置。 */
    private static final ObjectMapper CONFIG =
            new ObjectMapper()
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);

    private OperatorValues() {}

    /**
     * 读取已由注册 Schema 校验的固定节点配置，不回显异常输入。
     *
     * @param context 固定配置上下文。
     * @param type 当前算子配置类型。
     * @param <T> 配置类型。
     * @return 带默认值的配置。
     */
    public static <T> T config(PipelineContext context, Class<T> type) {
        try {
            return CONFIG.convertValue(context.getParameters(), type);
        } catch (IllegalArgumentException exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_INVALID_OPERATOR_CONFIG");
        }
    }

    /**
     * 返回保留身份、分区及源血缘的新样本，交由运行器重算指纹。
     *
     * @param input 输入样本。
     * @param payload 加工后的载荷。
     * @param tags 加工后的标签。
     * @return 不可变输出。
     */
    public static DataSample copy(
            DataSample input,
            Map<String, Object> payload,
            List<String> tags) {
        if (input.getPayload().equals(payload) && input.getTags().equals(tags)) {
            return input;
        }
        return new DataSample(
                input.getSampleId(),
                input.getModality(),
                input.getSplit(),
                input.getSourceLineage(),
                tags,
                payload);
    }

    /**
     * 读取标准或配置指定的顶层文本字段。
     *
     * @param sample 样本。
     * @param field 字段名。
     * @return 文本，字段缺失或类型不符时为空字符串。
     */
    public static String text(DataSample sample, String field) {
        var value = sample.getPayload().get(field);
        return value instanceof String text ? text : "";
    }

    /**
     * 计算 UTF-8 SHA-256，状态库仅保存摘要。
     *
     * @param value 待摘要文本。
     * @return 小写十六进制摘要。
     */
    public static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    /**
     * 验证批次的分区边界，外部 SPI 直接调用时也不得混用数据。
     *
     * @param input 当前批次。
     * @param context 固定分区。
     */
    public static void requireSplit(List<DataSample> input, PipelineContext context) {
        if (input.stream().anyMatch(sample -> sample.getSplit() != context.getSplit())) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_PARTITION_MISMATCH");
        }
    }
}
