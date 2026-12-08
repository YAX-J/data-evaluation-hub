package com.hub.core.vo.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.exception.HubException;
import java.lang.reflect.Modifier;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证发布版本传输视图没有可变字段或可修改的集合入口。 */
class DatasetVersionVOTest {

    /** 输入集合后续变化和 getter 返回值修改均不能改变版本快照。 */
    @Test
    void defensivelyCopiesSnapshotCollections() {
        var splits = new HashMap<>(Map.of("EVAL", 1L));
        var parents = new ArrayList<>(List.of("parent"));
        var view = snapshot(splits, parents);
        splits.put("EVAL", 99L);
        parents.clear();
        assertEquals(Map.of("EVAL", 1L), view.getSplits());
        assertEquals(List.of("parent"), view.getParentVersionIds());
        assertThrows(UnsupportedOperationException.class, () -> view.getSplits().clear());
        assertThrows(UnsupportedOperationException.class, () -> view.getParentVersionIds().clear());
    }

    /** Lombok 为 final 字段只生成 getter，不得暴露已发布快照的 setter。 */
    @Test
    void exposesOnlyReadonlySnapshotState() {
        assertTrue(Modifier.isFinal(DatasetVersionVO.class.getModifiers()));
        assertTrue(
                Arrays.stream(DatasetVersionVO.class.getDeclaredFields())
                        .filter(field -> !Modifier.isStatic(field.getModifiers()))
                        .allMatch(
                                field ->
                                        Modifier.isPrivate(field.getModifiers())
                                                && Modifier.isFinal(field.getModifiers())));
        assertFalse(
                Arrays.stream(DatasetVersionVO.class.getMethods())
                        .anyMatch(method -> method.getName().startsWith("set")));
    }

    /** 空值、非法摘要和负计数由构造入口拒绝，草稿摘要允许尚未确定。 */
    @Test
    void rejectsInvalidFieldsAtConstructionBoundary() {
        var view = snapshot(Map.of("EVAL", 1L), List.of());
        assertThrows(HubException.class, () -> view.toBuilder().id(" ").build());
        assertThrows(HubException.class, () -> view.toBuilder().splits(null).build());
        assertThrows(HubException.class, () -> view.toBuilder().parentVersionIds(null).build());
        assertThrows(HubException.class, () -> view.toBuilder().sampleCount(-1).build());
        assertThrows(HubException.class, () -> view.toBuilder().contentHash("invalid").build());
        assertNull(view.toBuilder().status("DRAFT").contentHash(null).build().getContentHash());
    }

    /**
     * 构造包含真实字段约束的测试快照，不执行任何业务发布流程。
     *
     * @param splits 分区计数。
     * @param parents 父引用。
     * @return 用于边界校验的只读视图。
     */
    private DatasetVersionVO snapshot(Map<String, Long> splits, List<String> parents) {
        return new DatasetVersionVO(
                "version",
                "v1",
                "a".repeat(64),
                "PUBLISHED",
                1,
                splits,
                parents,
                OffsetDateTime.parse("2026-12-04T00:00:00Z"),
                "PASSED",
                "PASSED",
                true,
                null,
                null);
    }
}
