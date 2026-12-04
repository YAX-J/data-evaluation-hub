package com.hub.pipeline.contract;

import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.DataSampleFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 样本规范化及内容指纹服务，为不可变样本生成或验证确定性哈希。 */
@Service
@Validated
public class DataSampleService implements DataSampleFactory {

    /**
     * 规范化样本内容并生成新样本；已有指纹必须与内容一致，不能静默覆盖。
     *
     * @param source 待规范化的输入样本，可尚未包含指纹。
     * @return 带有正确内容指纹的新不可变样本。
     * @throws com.hub.core.exception.HubException 输入无效或已有指纹与内容不匹配时抛出。
     */
    @Override
    public DataSample create(DataSample source) {
        requireSample(source);
        // 先规范化稳定快照，避免字段顺序和等值数值表示影响指纹。
        Map<String, Object> normalized = CanonicalJson.snapshot(source.getPayload());
        String hash = fingerprint(source.getModality(), normalized);

        // 已有指纹必须验证，不能通过覆盖指纹掩盖内容变化。
        if (source.getContentHash() != null && !hash.equals(source.getContentHash())) {
            throw mismatch();
        }

        return new DataSample(
                source.getSampleId(),
                source.getModality(),
                source.getSplit(),
                source.getSourceLineage(),
                source.getTags(),
                normalized,
                hash);
    }

    /**
     * 显式检查样本指纹是否存在且与规范化内容匹配。
     *
     * @param sample 当前输入或待验证的样本。
     * @throws com.hub.core.exception.HubException 输入无效或指纹缺失、不匹配时抛出。
     */
    @Override
    public void verify(DataSample sample) {
        requireSample(sample);

        if (sample.getContentHash() == null
                || !sample.getContentHash()
                        .equals(
                                fingerprint(
                                        sample.getModality(),
                                        CanonicalJson.snapshot(sample.getPayload())))) {
            throw mismatch();
        }
    }

    /**
     * 按 v1 协议编码模态和规范化载荷，计算确定性 SHA-256 指纹。
     *
     * @param modality 样本的数据模态。
     * @param payload 已完成数值规范化和对象键排序的 JSON 载荷。
     * @return 长度为 64 的小写十六进制内容指纹。
     */
    private static String fingerprint(Modality modality, Map<String, Object> payload) {
        // v1 编码包含模态和载荷，不包含身份、分区、来源与标签。
        String input =
                "hub-sample-v1\n" + modality.name() + "\n" + CanonicalJson.canonical(payload);

        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", exception);
        }
    }

    /**
     * 检查调用方是否传入样本。
     *
     * @param sample 当前输入或待验证的样本。
     * @throws com.hub.core.exception.HubException 样本为空时抛出。
     */
    private static void requireSample(DataSample sample) {
        if (sample == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "sample is required");
        }
    }

    /**
     * 创建内容指纹缺失或不匹配的统一领域异常。
     *
     * @return 不包含样本正文的领域异常。
     */
    private static HubException mismatch() {
        return new HubException(
                ErrorCode.CONTENT_HASH_MISMATCH,
                "Sample contentHash is missing or does not match its content");
    }
}
