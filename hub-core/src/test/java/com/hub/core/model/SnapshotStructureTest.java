package com.hub.core.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.contract.registry.PluginDescriptor;
import java.lang.reflect.Modifier;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 防止公开快照在后续迭代中意外变为可写对象。 */
class SnapshotStructureTest {

    /** 验证已发布快照不可继承、实例字段私有且只读，并且不存在公开 setter。 */
    @Test
    void publishedSnapshotsRemainReadOnly() {
        for (Class<?> snapshot :
                List.of(DataSample.class, DatasetVersion.class, PluginDescriptor.class)) {
            assertTrue(Modifier.isFinal(snapshot.getModifiers()), snapshot.getSimpleName());
            for (var field : snapshot.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    assertTrue(Modifier.isPrivate(field.getModifiers()), field.getName());
                    assertTrue(Modifier.isFinal(field.getModifiers()), field.getName());
                }
            }
            for (var method : snapshot.getMethods()) {
                assertFalse(method.getName().startsWith("set"), method.getName());
            }
        }
    }
}
