package com.hub.infra.security;

import com.hub.core.bo.dataset.DatasetShard;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 以租约认证精确分片内容，证明只能由持有当前任务租约的执行服务签发。 */
public final class PipelinePrivacyProof {

    /** 可产生执行证据的内置算子标识。 */
    public static final String OPERATOR_ID = "hub.privacy.redact";

    /** 证明协议版本，纳入签名以隔离后续协议演进。 */
    private static final String PROTOCOL = "hub-pipeline-privacy-v1";

    /** 工具类不实例化。 */
    private PipelinePrivacyProof() {}

    /**
     * 流式计算本地 Parquet 文件字节指纹，跨服务使用同一编码。
     *
     * @param path 读入或待核验的精确分片。
     * @return 分片 SHA-256。
     * @throws IOException 无法读取分片。
     */
    public static String fingerprint(Path path) throws IOException {
        try (var input = new DigestInputStream(Files.newInputStream(path), MessageDigest.getInstance("SHA-256"))) {
            input.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(input.getMessageDigest().digest());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("分片指纹算法不可用");
        }
    }

    /**
     * 签发指定任务冻结图及输出字节的租约绑定证明。
     *
     * @param leaseToken 当前随机租约。
     * @param attempt 租约代次。
     * @param projectId 产出项目。
     * @param taskId 控制面任务。
     * @param versionId 产出版本。
     * @param definitionHash 冻结图与插件绑定指纹。
     * @param shard 接收端确认的对象身份和目录。
     * @param fingerprint 通过脱敏收尾的真实分片字节指纹。
     * @return 固定长度 HMAC 证明。
     */
    public static String sign(
            String leaseToken, int attempt, String projectId, String taskId, String versionId,
            String definitionHash, DatasetShard shard, String fingerprint) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(leaseToken.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            var fields = String.join("\n", PROTOCOL, projectId, taskId, versionId, definitionHash,
                    Integer.toString(attempt), Integer.toString(shard.getIndex()), shard.getObjectKey(),
                    shard.getObjectVersionId(), Long.toString(shard.getSampleCount()),
                    Long.toString(shard.getStorageBytes()), fingerprint);
            return HexFormat.of().formatHex(mac.doFinal(fields.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("脱敏证明签名不可用");
        }
    }
}
