package com.hub.controlplane.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 状态机、幂等输入摘要和敏感元数据边界的单元验证。 */
class TaskRulesTest {

    /** 验证正常执行、暂停恢复和终态隔离，不能从终态重新开始。 */
    @Test
    void allowsOnlyExplicitTransitions() {
        TaskRules.transition(TaskStatus.QUEUED, TaskStatus.RUNNING);
        TaskRules.transition(TaskStatus.RUNNING, TaskStatus.PAUSED);
        TaskRules.transition(TaskStatus.PAUSED, TaskStatus.QUEUED);
        TaskRules.transition(TaskStatus.RUNNING, TaskStatus.PENDING);
        for (var status :
                new TaskStatus[] {TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED}) {
            TaskRules.transition(TaskStatus.RUNNING, status);
            assertTrue(TaskRules.terminal(status));
            assertThrows(
                    HubException.class, () -> TaskRules.transition(status, TaskStatus.RUNNING));
        }
        assertThrows(
                HubException.class,
                () -> TaskRules.transition(TaskStatus.QUEUED, TaskStatus.SUCCEEDED));
        assertThrows(
                HubException.class,
                () -> TaskRules.transition(TaskStatus.PAUSED, TaskStatus.RUNNING));
        assertFalse(TaskRules.terminal(TaskStatus.RUNNING));
    }

    /** 验证任务类型绑定真实业务权限，门禁不能降为普通项目读取权限。 */
    @Test
    void mapsTypesToPermissions() {
        assertEquals(Permission.DATASET_WRITE, TaskRules.permission(TaskType.DATASET_IMPORT));
        assertEquals(Permission.PIPELINE_WRITE, TaskRules.permission(TaskType.PIPELINE));
        assertEquals(Permission.EVAL_WRITE, TaskRules.permission(TaskType.EVALUATION));
        assertEquals(Permission.GATE_WRITE, TaskRules.permission(TaskType.GATE_EVALUATION));
    }

    /** 验证不同 JSON 键顺序获得相同摘要，变更值会改变提交身份。 */
    @Test
    void hashesCanonicalObjectOrder() {
        var first = new LinkedHashMap<String, Object>();
        first.put("a", 1);
        first.put("b", Map.of("y", 2, "x", 1));
        var second = new LinkedHashMap<String, Object>();
        second.put("b", Map.of("x", 1, "y", 2));
        second.put("a", 1);
        assertEquals(
                TaskRules.digest(TaskRules.json(first)), TaskRules.digest(TaskRules.json(second)));
        assertFalse(
                TaskRules.digest(TaskRules.json(first))
                        .equals(TaskRules.digest(TaskRules.json(Map.of("a", 2)))));
    }

    /** 元数据不能包含秘密、超大正文或过深结构，异常不能回显原值。 */
    @Test
    void rejectsUnsafeMetadataWithoutEchoingSecrets() {
        var failure =
                assertThrows(
                        HubException.class,
                        () ->
                                TaskRules.json(
                                        Map.of("config", Map.of("secret", "test-only-secret"))));
        assertFalse(failure.getMessage().contains("test-only-secret"));
        assertThrows(HubException.class, () -> TaskRules.json(Map.of("data", "x".repeat(65537))));
        Map<String, Object> value = Map.of("leaf", 1);
        for (int depth = 0; depth < 34; depth++) {
            value = Map.of("child", value);
        }
        var nested = value;
        assertThrows(HubException.class, () -> TaskRules.json(nested));
    }
}
