package com.hub.core.vo.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.exception.HubException;
import com.hub.core.support.JsonTestSupport;
import java.lang.reflect.Modifier;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证评测套件只读投影没有 setter、集合不可修改，且构建与 JSON 往返保留全部字段。 */
class EvalSuiteVOTest {

    /** Lombok 构建器可构建只读投影，集合入口在构建后立即不可修改。 */
    @Test
    void buildsReadonlyProjectionWithBuilder() {
        var suite = EvalSuiteVO.builder()
                .id("suite")
                .name("套件")
                .datasetId("dataset")
                .datasetVersionId("version")
                .evaluatorIds(List.of("metric-a", "metric-b"))
                .config(Map.of("benchmark", "native"))
                .createdAt(time())
                .build();

        assertEquals("suite", suite.getId());
        assertEquals(List.of("metric-a", "metric-b"), suite.getEvaluatorIds());
        assertEquals("native", suite.getConfig().get("benchmark"));
        assertThrows(UnsupportedOperationException.class, () -> suite.getEvaluatorIds().clear());
        assertThrows(UnsupportedOperationException.class, () -> suite.getConfig().clear());
        assertThrows(UnsupportedOperationException.class, () -> suite.getConfig().put("x", 1));
    }

    /** 输入集合在构造后继续变化不影响已冻结投影；映射保留原始迭代顺序和空值项。 */
    @Test
    void defensivelyCopiesCollections() {
        var evaluators = new ArrayList<>(List.of("metric-a", "metric-b"));
        var config = new LinkedHashMap<String, Object>();
        config.put("threshold", 0.5);
        config.put("benchmark", "native");
        config.put("optional", null);
        var suite = new EvalSuiteVO("suite", "套件", "dataset", "version", evaluators, config, time());
        evaluators.clear();
        config.put("benchmark", "changed");

        assertEquals(List.of("metric-a", "metric-b"), suite.getEvaluatorIds());
        assertEquals("native", suite.getConfig().get("benchmark"));
        assertTrue(suite.getConfig().containsKey("optional"));
        assertEquals(List.of("threshold", "benchmark", "optional"), List.copyOf(suite.getConfig().keySet()));
    }

    /**
     * JSON 序列化与恢复保留全部字段，恢复后的集合入口同样不可修改。
     *
     * @throws Exception JSON 编解码失败时由测试框架报告。
     */
    @Test
    void roundTripsJsonSnapshot() throws Exception {
        var suite = EvalSuiteVO.builder()
                .id("suite")
                .name("套件")
                .datasetId("dataset")
                .datasetVersionId("version")
                .evaluatorIds(List.of("metric-a"))
                .config(Map.of("benchmark", "native", "threshold", 0.5))
                .createdAt(time())
                .build();
        var mapper = JsonTestSupport.mapper();
        var restored = mapper.readValue(mapper.writeValueAsString(suite), EvalSuiteVO.class);

        assertEquals(suite, restored);
        assertThrows(UnsupportedOperationException.class, () -> restored.getConfig().clear());
    }

    /** 最终类、私有最终字段且不存在 setter，避免 Lombok 暴露可写入口。 */
    @Test
    void exposesOnlyReadonlyState() {
        assertTrue(Modifier.isFinal(EvalSuiteVO.class.getModifiers()));
        assertTrue(
                Arrays.stream(EvalSuiteVO.class.getDeclaredFields())
                        .filter(field -> !Modifier.isStatic(field.getModifiers()))
                        .allMatch(
                                field ->
                                        Modifier.isPrivate(field.getModifiers())
                                                && Modifier.isFinal(field.getModifiers())));
        assertFalse(
                Arrays.stream(EvalSuiteVO.class.getMethods())
                        .anyMatch(method -> method.getName().startsWith("set")));
    }

    /** 必填字段为空引用由构造入口拒绝，空集合作为合法边界保留。 */
    @Test
    void rejectsMissingFieldsAndAllowsEmptyCollections() {
        assertThrows(HubException.class, () -> EvalSuiteVO.builder().build());
        assertThrows(HubException.class, () -> suite(null, List.of("metric-a"), Map.of(), time()));
        assertThrows(HubException.class, () -> suite("suite", null, Map.of(), time()));
        assertThrows(HubException.class, () -> suite("suite", List.of(" "), Map.of(), time()));
        assertThrows(HubException.class, () -> suite("suite", List.of("metric-a"), null, time()));
        assertThrows(HubException.class, () -> suite("suite", List.of("metric-a"), Map.of(), null));
        assertEquals(List.of(), suite("suite", List.of(), Map.of(), time()).getEvaluatorIds());
    }

    /**
     * 构造只覆盖必填字段的只读套件投影，用于边界校验。
     *
     * @param id 套件标识。
     * @param evaluatorIds 评判器标识。
     * @param config 指标参数。
     * @param createdAt 创建时间。
     * @return 只读套件投影。
     */
    private EvalSuiteVO suite(
            String id,
            List<String> evaluatorIds,
            Map<String, Object> config,
            OffsetDateTime createdAt) {
        return new EvalSuiteVO(id, "套件", "dataset", "version", evaluatorIds, config, createdAt);
    }

    /**
     * 返回固定创建时间，保证测试不依赖系统时钟。
     *
     * @return 固定时间。
     */
    private OffsetDateTime time() {
        return OffsetDateTime.parse("2026-12-04T00:00:00Z");
    }
}
