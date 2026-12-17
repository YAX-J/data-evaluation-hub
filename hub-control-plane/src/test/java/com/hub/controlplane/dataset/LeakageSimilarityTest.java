package com.hub.controlplane.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.controller.common.ApiExceptionHandler;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.mapper.dataset.LeakageMapper;
import com.hub.controlplane.service.dataset.DatasetVersionService;
import com.hub.controlplane.service.dataset.LeakageSimilarity;
import com.hub.controlplane.service.impl.dataset.LeakageScanServiceImpl;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.dataset.LineageEdgeVO;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 验证跨区指纹、Unicode 近重复、5% 污染、硬分区和完整 DAG 边界。 */
class LeakageSimilarityTest {

    /** 使用真实导入编码与泄漏算法。 */
    private final DatasetSampleConverter converter = new DatasetSampleConverter();

    /** 实际扫描规则。 */
    private final LeakageSimilarity similarity = new LeakageSimilarity(converter);

    /** 同内容不同分区、标识和标签仍然精确命中，原快照指纹保持区分。 */
    @Test
    void crossSplitHashExcludesEnvelopeAndLabels() {
        var train =
                new DatasetSampleVO(
                        "train",
                        Modality.TEXT,
                        DataSplit.TRAIN,
                        Map.of("prompt", "相同内容", "id", "train", "split", "TRAIN"),
                        List.of("训练"));
        var eval =
                new DatasetSampleVO(
                        "eval",
                        Modality.TEXT,
                        DataSplit.EVAL,
                        Map.of("prompt", "相同内容", "id", "eval", "split", "EVAL"),
                        List.of("评测"));
        assertEquals(similarity.contentHash(train), similarity.contentHash(eval));
        assertNotEquals(converter.fingerprint(train), converter.fingerprint(eval));
    }

    /** 20 条候选中一条跨区重复产生 5% 污染，近重复修改仍被检出。 */
    @Test
    void detectsFivePercentExactAndNearDuplicateFixtures() {
        var training = sample("训练数据中的黄金问答需要严格隔离，避免污染正式评测结果。", DataSplit.TRAIN);
        long exact = 0;
        long near = 0;
        var grams = similarity.grams(training, 3, 1000);
        for (int index = 0; index < 20; index++) {
            var candidate =
                    sample(
                            index == 0
                                    ? training.getPayload().get("prompt").toString()
                                    : "astronomy galaxy orbit planet number " + index,
                            DataSplit.EVAL);

            if (similarity.contentHash(training).equals(similarity.contentHash(candidate))) {
                exact++;
            }

            var modified =
                    sample(
                            index == 0
                                    ? training.getPayload().get("prompt") + "！"
                                    : "不同领域的气候报告" + index,
                            DataSplit.GOLD);

            if (similarity.jaccard(grams, similarity.grams(modified, 3, 1000)) >= 0.8) {
                near++;
            }
        }
        assertEquals(0.05, (double) exact / 20, 1e-9);
        assertEquals(0.05, (double) near / 20, 1e-9);
    }

    /** Unicode 全半角、小写和空白规整一致，空文本不产生近似证据。 */
    @Test
    void normalizesUnicodeAndRejectsOversizedOrInvalidGramSettings() {
        assertEquals(
                similarity.grams(sample("ＡＢＣ  中国", DataSplit.EVAL), 3, 100),
                similarity.grams(sample("abc 中国", DataSplit.TRAIN), 3, 100));
        assertEquals(0, similarity.jaccard(Set.of(), Set.of()));
        assertEquals(1, similarity.jaccard(Set.of("甲", "乙"), Set.of("甲", "乙")));
        assertThrows(
                HubException.class, () -> similarity.grams(sample("超长文本", DataSplit.EVAL), 3, 2));
        assertThrows(
                HubException.class, () -> similarity.grams(sample("内容", DataSplit.EVAL), 0, 10));
    }

    /** 空候选和任何 TRAIN 混入正式套件都必须拒绝。 */
    @Test
    void rejectsTrainingAndEmptyEvaluationBindings() {
        for (var snapshot : List.of(version(1, 0, 0), version(1, 1, 0), version(0, 0, 0))) {
            var rejected = assertThrows(HubException.class,
                    () -> LeakageScanServiceImpl.requireEvaluationOnly(snapshot));
            assertEquals(ErrorCode.EVALUATION_SPLIT_INVALID, rejected.getErrorCode());
            assertEquals(409, new ApiExceptionHandler(new ObjectMapper()).domain(rejected).getStatusCode().value());
        }
        LeakageScanServiceImpl.requireEvaluationOnly(version(0, 1, 1));
    }

    /** 缺少扫描报告时，控制面返回专用冲突码，纯训练版本仍可跳过评测扫描。 */
    @Test
    void requiresScanForEvaluationPublication() {
        var service = new LeakageScanServiceImpl(null, null, null, mock(LeakageMapper.class),
                null, null, null, null);
        service.requirePublishable("project", version(1, 0, 0));
        var rejected = assertThrows(HubException.class,
                () -> service.requirePublishable("project", version(0, 0, 1)));
        assertEquals(ErrorCode.LEAKAGE_SCAN_REQUIRED, rejected.getErrorCode());
        assertEquals(409, new ApiExceptionHandler(new ObjectMapper()).domain(rejected).getStatusCode().value());
    }

    /** 菱形血缘合法，完整链上的环、自环和长链均被正确处理。 */
    @Test
    void validatesWholeGraphWithoutRecursiveDepthLimit() {
        var rules = new DatasetVersionService();
        rules.validateGraph(
                List.of(edge("a", "b"), edge("a", "c"), edge("b", "d"), edge("c", "d")));
        assertThrows(HubException.class, () -> rules.validateGraph(List.of(edge("a", "a"))));
        assertThrows(
                HubException.class,
                () -> rules.validateGraph(List.of(edge("a", "b"), edge("b", "c"), edge("c", "a"))));
        var edges = new ArrayList<LineageEdgeVO>();
        for (int index = 0; index < 10000; index++) {
            edges.add(edge("v" + index, "v" + (index + 1)));
        }
        rules.validateGraph(edges);
        assertTrue(edges.size() > 1000);
    }

    /**
     * 构造安全文本夹具。
     *
     * @param text 文本。
     * @param split 分区。
     * @return 标准样本。
     */
    private DatasetSampleVO sample(String text, DataSplit split) {
        return new DatasetSampleVO(
                "sample", Modality.TEXT, split, Map.of("prompt", text), List.of());
    }

    /**
     * 构造用于分区检查的冻结视图。
     *
     * @param train 训练数。
     * @param eval 评测数。
     * @param gold 黄金数。
     * @return 版本行。
     */
    private DatasetVersionRow version(
            long train,
            long eval,
            long gold) {
        var view =
                new DatasetVersionVO(
                        "version",
                        "v1",
                        "a".repeat(64),
                        "PUBLISHED",
                        train + eval + gold,
                        Map.of("TRAIN", train, "EVAL", eval, "GOLD", gold),
                        List.of(),
                        OffsetDateTime.now(),
                        "PASSED",
                        "PASSED",
                        true,
                        "import",
                        null);
        return new DatasetVersionRow(
                view, "project", "dataset", Modality.TEXT, "import", "s3://bucket/key");
    }

    /**
     * 构造血缘边。
     *
     * @param source 父节点。
     * @param target 子节点。
     * @return 边。
     */
    private LineageEdgeVO edge(String source, String target) {
        return new LineageEdgeVO(source + target, source, target, "import@1", "run");
    }
}
