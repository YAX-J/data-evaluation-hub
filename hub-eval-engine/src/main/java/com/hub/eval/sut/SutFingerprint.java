package com.hub.eval.sut;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.model.DataSample;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** 将参与实际调用的配置及样本内容转换为稳定指纹。 */
public final class SutFingerprint {

    /** 所有层级的对象键按字典序序列化。 */
    private static final ObjectMapper JSON =
            new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    /** 禁止实例化。 */
    private SutFingerprint() {}

    /**
     * 按适配器及固定的调用配置计算指纹。
     *
     * @param adapter 适配器标识。
     * @param config 调用配置。
     * @return 小写 SHA-256。
     */
    public static String config(String adapter, SutConfig config) {
        return hash(List.of(adapter, config.getEndpoint().toASCIIString(),
                config.getCredentialRef() == null ? "" : config.getCredentialRef(), config.getParameters()));
    }

    /**
     * 从实际推理内容重新计算指纹。
     *
     * @param sample 样本。
     * @return 小写 SHA-256。
     */
    public static String sample(DataSample sample) {
        return hash(List.of(sample.getModality().name(), sample.getPayload()));
    }

    /**
     * 对规范 JSON 字节求 SHA-256。
     *
     * @param value 受控 JSON 值。
     * @return 小写 SHA-256。
     */
    public static String hash(Object value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
        } catch (NoSuchAlgorithmException | JsonProcessingException exception) {
            throw new IllegalArgumentException("无法生成推理内容指纹");
        }
    }
}
