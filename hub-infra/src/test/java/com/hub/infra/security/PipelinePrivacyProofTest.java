package com.hub.infra.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.hub.core.bo.dataset.DatasetShard;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 验证脱敏证明不会跨内容、版本或租约代次复用。 */
class PipelinePrivacyProofTest {

    /**
     * 字节相同的副本能通过核对，改写后的产物与下一租约得到不同证明。
     *
     * @param directory JUnit 隔离目录。
     * @throws IOException 临时测试对象无法读写。
     */
    @Test
    void bindsExactContentAndLease(@TempDir Path directory) throws IOException {
        var staged = Files.writeString(directory.resolve("staged"), "redacted");
        var copy = Files.copy(staged, directory.resolve("copy"));
        var shard = new DatasetShard(0, "output/part-0", "object-revision", 1, Files.size(staged));
        var fingerprint = PipelinePrivacyProof.fingerprint(staged);
        var proof = PipelinePrivacyProof.sign("lease", 1, "p", "t", "v", "definition", shard, fingerprint);

        assertEquals(proof, PipelinePrivacyProof.sign("lease", 1, "p", "t", "v", "definition", shard,
                PipelinePrivacyProof.fingerprint(copy)));
        assertNotEquals(proof, PipelinePrivacyProof.sign("lease", 2, "p", "t", "v", "definition", shard, fingerprint));
        assertNotEquals(proof, PipelinePrivacyProof.sign("lease", 1, "p", "t", "other", "definition", shard, fingerprint));
        Files.writeString(copy, "different");
        assertNotEquals(proof, PipelinePrivacyProof.sign("lease", 1, "p", "t", "v", "definition", shard,
                PipelinePrivacyProof.fingerprint(copy)));
    }
}
