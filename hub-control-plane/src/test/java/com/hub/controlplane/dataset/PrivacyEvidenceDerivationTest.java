package com.hub.controlplane.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.controlplane.service.dataset.PrivacyEvidenceAggregate;
import com.hub.controlplane.service.dataset.PrivacyEvidenceDerivation;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.vo.dataset.DatasetSampleVO;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证自动证据只从完整覆盖的脱敏算子标记派生，缺失或非法计数不能冒充证据。 */
class PrivacyEvidenceDerivationTest {

    /** 全部行带检查标记时聚合替换数量并绑定冻结算子。 */
    @Test
    void aggregatesFullyCoveredShard() {
        var result =
                PrivacyEvidenceDerivation.aggregate(
                        List.of(sample(List.of("piiChecked=true", "redactedCount=2")),
                                sample(List.of("piiChecked=true", "redactedCount=3"))),
                        "hub.privacy.redact",
                        "1.0.0",
                        "task");

        assertTrue(result.isCovered());
        assertEquals(5L, result.getRedactedCount());
        assertEquals("hub.privacy.redact", result.getOperatorId());
        assertEquals("1.0.0", result.getOperatorVersion());
        assertEquals("task", result.getTaskId());
    }

    /** 任一行没有检查标记时整个分片不能作为自动证据。 */
    @Test
    void rejectsPartiallyCoveredShard() {
        var result =
                PrivacyEvidenceDerivation.aggregate(
                        List.of(sample(List.of("piiChecked=true", "redactedCount=2")),
                                sample(List.of("redactedCount=2"))),
                        "hub.privacy.redact",
                        "1.0.0",
                        "task");

        assertFalse(result.isCovered());
        assertEquals(0L, result.getRedactedCount());
    }

    /** 缺失、重复或非法的替换计数不能被当作自动证据。 */
    @Test
    void rejectsMissingOrInvalidRedactedCount() {
        for (var tags :
                List.of(
                        List.of("piiChecked=true"),
                        List.of("piiChecked=true", "redactedCount=-1"),
                        List.of("piiChecked=true", "redactedCount=two"),
                        List.of("piiChecked=true", "redactedCount=1", "redactedCount=2"))) {
            assertFalse(
                    PrivacyEvidenceDerivation.aggregate(
                                    List.of(sample(tags)),
                                    "hub.privacy.redact",
                                    "1.0.0",
                                    "task")
                            .isCovered());
        }
    }

    /** 空分片不能被视为自动证据，避免空集合上的真空成立。 */
    @Test
    void rejectsEmptyShard() {
        PrivacyEvidenceAggregate result =
                PrivacyEvidenceDerivation.aggregate(
                        List.of(), "hub.privacy.redact", "1.0.0", "task");

        assertFalse(result.isCovered());
    }

    /**
     * 构造带标签的真实样本视图。
     *
     * @param tags 脱敏算子写入的标签。
     * @return 标准样本。
     */
    private DatasetSampleVO sample(List<String> tags) {
        return new DatasetSampleVO(
                "sample", Modality.TEXT, DataSplit.EVAL, Map.of("prompt", "text"), tags);
    }
}
