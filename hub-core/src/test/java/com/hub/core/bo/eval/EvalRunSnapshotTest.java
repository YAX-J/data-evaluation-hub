package com.hub.core.bo.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.exception.HubException;
import com.hub.core.support.JsonTestSupport;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证评测任务快照不可变、子任务关联被防御性复制，且 JSON 往返保留固定请求。 */
class EvalRunSnapshotTest {

    /** Lombok 构建器可构建只读快照，子任务关联在构建后立即不可修改。 */
    @Test
    void buildsReadonlySnapshotWithBuilder() {
        var snapshot =
                EvalRunSnapshot.builder()
                        .id("run")
                        .request(request())
                        .requestHash("a".repeat(64))
                        .children(Map.of("sut-a", "child-a"))
                        .createdAt(time())
                        .build();

        assertEquals("run", snapshot.getId());
        assertEquals("suite", snapshot.getRequest().getSuiteId());
        assertEquals("a".repeat(64), snapshot.getRequestHash());
        assertEquals(Map.of("sut-a", "child-a"), snapshot.getChildren());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.getChildren().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.getChildren().put("sut-b", "child-b"));
    }

    /** 输入关联在构造后继续变化不影响已冻结快照；映射保留原始迭代顺序。 */
    @Test
    void defensivelyCopiesChildren() {
        var children = new LinkedHashMap<String, String>();
        children.put("sut-b", "child-b");
        children.put("sut-a", "child-a");
        var snapshot =
                new EvalRunSnapshot("run", request(), "a".repeat(64), children, time());
        children.clear();

        assertEquals(Map.of("sut-a", "child-a", "sut-b", "child-b"), snapshot.getChildren());
        assertEquals(List.of("sut-b", "sut-a"), List.copyOf(snapshot.getChildren().keySet()));
    }

    /**
     * JSON 序列化与恢复保留固定请求、请求指纹、子任务关联和创建时间。
     *
     * @throws Exception JSON 编解码失败时由测试框架报告。
     */
    @Test
    void roundTripsJsonSnapshot() throws Exception {
        var snapshot =
                new EvalRunSnapshot("run", request(), "a".repeat(64), Map.of("sut-a", "child-a"), time());
        var mapper = JsonTestSupport.mapper();
        var restored =
                mapper.readValue(mapper.writeValueAsString(snapshot), EvalRunSnapshot.class);

        assertEquals("run", restored.getId());
        assertEquals("a".repeat(64), restored.getRequestHash());
        assertEquals("评测", restored.getRequest().getName());
        assertEquals("suite", restored.getRequest().getSuiteId());
        assertEquals(List.of("sut-a"), restored.getRequest().getSutIds());
        assertEquals(4, restored.getRequest().getConcurrency());
        assertEquals(
                0,
                restored.getRequest().getSamplingRate().compareTo(new BigDecimal("0.5")));
        assertEquals(1024L, restored.getRequest().getTokenBudget());
        assertEquals(Map.of("sut-a", "child-a"), restored.getChildren());
        assertEquals(time(), restored.getCreatedAt());
        assertThrows(UnsupportedOperationException.class, () -> restored.getChildren().clear());
    }

    /** 最终类、私有最终字段且不存在 setter，避免 Lombok 暴露可写入口。 */
    @Test
    void exposesOnlyReadonlyState() {
        assertTrue(Modifier.isFinal(EvalRunSnapshot.class.getModifiers()));
        assertTrue(
                Arrays.stream(EvalRunSnapshot.class.getDeclaredFields())
                        .filter(field -> !Modifier.isStatic(field.getModifiers()))
                        .allMatch(
                                field ->
                                        Modifier.isPrivate(field.getModifiers())
                                                && Modifier.isFinal(field.getModifiers())));
        assertFalse(
                Arrays.stream(EvalRunSnapshot.class.getMethods())
                        .anyMatch(method -> method.getName().startsWith("set")));
    }

    /** 必填字段为空引用由构造入口拒绝，空子任务关联作为合法边界保留。 */
    @Test
    void rejectsMissingFieldsAndAllowsEmptyChildren() {
        assertThrows(HubException.class, () -> EvalRunSnapshot.builder().build());
        assertThrows(
                HubException.class,
                () -> new EvalRunSnapshot(null, request(), "a".repeat(64), Map.of(), time()));
        assertThrows(
                HubException.class,
                () -> new EvalRunSnapshot("run", null, "a".repeat(64), Map.of(), time()));
        assertThrows(
                HubException.class,
                () -> new EvalRunSnapshot("run", request(), null, Map.of(), time()));
        assertThrows(
                HubException.class, () -> new EvalRunSnapshot("run", request(), "a".repeat(64), null, time()));
        assertThrows(
                HubException.class,
                () -> new EvalRunSnapshot("run", request(), "a".repeat(64), Map.of(), null));
        assertEquals(
                Map.of(),
                new EvalRunSnapshot("run", request(), "a".repeat(64), Map.of(), time())
                        .getChildren());
    }

    /**
     * 创建固定的评测提交请求夹具，覆盖取样率与 Token 预算字段。
     *
     * @return 固定提交请求。
     */
    private EvalRunRequest request() {
        var request = new EvalRunRequest();
        request.setName("评测");
        request.setSuiteId("suite");
        request.setSutIds(List.of("sut-a"));
        request.setConcurrency(4);
        request.setSamplingRate(new BigDecimal("0.5"));
        request.setTokenBudget(1024L);

        return request;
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
