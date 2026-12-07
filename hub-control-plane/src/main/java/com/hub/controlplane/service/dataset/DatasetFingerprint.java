package com.hub.controlplane.service.dataset;

import com.hub.controlplane.mapper.dataset.DatasetMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 按完整目录和固定顺序计算版本内容指纹，内存不随样本数增长。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class DatasetFingerprint {

    /** 当前服务样本目录。 */
    private final DatasetMapper datasets;

    /**
     * 在已有版本事务内计算摘要，避免游标退化为整批载入。
     *
     * @param project 项目。
     * @param version 版本。
     * @return 确定性的 SHA-256。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String calculate(String project, String version) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            datasets.fingerprintRows(
                    project,
                    version,
                    context -> {
                        var value = context.getResultObject();
                        var id = value.getSampleId();
                        digest.update(
                                (id.length()
                                                + ":"
                                                + id
                                                + ":"
                                                + value.getSplit()
                                                + ":"
                                                + value.getContentHash()
                                                + "\n")
                                        .getBytes(StandardCharsets.UTF_8));
                    });

            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception exception) {
            throw new IllegalStateException("版本内容摘要无法生成");
        }
    }
}
