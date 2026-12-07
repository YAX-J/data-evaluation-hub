package com.hub.controlplane.service.task;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 控制面的任务规则与有界 JSON 编码，不向 core 放入业务判断。 */
public final class TaskRules {

    /** 排序对象键保证请求摘要不受 JSON 字段声明顺序影响。 */
    private static final ObjectMapper JSON =
            new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    /** 仅供静态业务辅助方法使用。 */
    private TaskRules() {}

    /**
     * 获取任务类型所需权限。
     *
     * @param type 任务类型。
     * @return 真实业务权限。
     */
    public static Permission permission(TaskType type) {
        return switch (type) {
            case DATASET_IMPORT, LEAKAGE_SCAN -> Permission.DATASET_WRITE;
            case PIPELINE -> Permission.PIPELINE_WRITE;
            case EVALUATION -> Permission.EVAL_WRITE;
            case GATE_EVALUATION -> Permission.GATE_WRITE;
        };
    }

    /**
     * 判断是否终态。
     *
     * @param status 当前状态。
     * @return 已结束时为真。
     */
    public static boolean terminal(TaskStatus status) {
        return Set.of(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED)
                .contains(status);
    }

    /**
     * 检查允许的状态边，重放相同状态不产生新事件。
     *
     * @param from 原状态。
     * @param to 目标状态。
     */
    public static void transition(TaskStatus from, TaskStatus to) {
        boolean allowed =
                from == to
                        || switch (from) {
                            case QUEUED, PENDING ->
                                    Set.of(
                                                    TaskStatus.RUNNING,
                                                    TaskStatus.PAUSED,
                                                    TaskStatus.CANCELLED,
                                                    TaskStatus.FAILED)
                                            .contains(to);
                            case RUNNING ->
                                    Set.of(
                                                    TaskStatus.PENDING,
                                                    TaskStatus.PAUSED,
                                                    TaskStatus.SUCCEEDED,
                                                    TaskStatus.FAILED,
                                                    TaskStatus.CANCELLED)
                                            .contains(to);
                            case PAUSED ->
                                    Set.of(
                                                    TaskStatus.QUEUED,
                                                    TaskStatus.CANCELLED,
                                                    TaskStatus.FAILED)
                                            .contains(to);
                            case SUCCEEDED, FAILED, CANCELLED -> false;
                        };

        if (!allowed) {
            throw new HubException(ErrorCode.CONFLICT, "任务状态不允许该流转");
        }
    }

    /**
     * 编码不含秘密的有界任务元数据。
     *
     * @param value JSON 对象或可序列化请求。
     * @return 确定性的 JSON。
     */
    public static String json(Object value) {
        try {
            var tree = JSON.valueToTree(value);
            inspect(tree, 0);
            var bytes = JSON.writeValueAsBytes(tree);

            if (bytes.length > 65536) {
                throw new IllegalArgumentException();
            }

            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "任务元数据必须为有界 JSON 且不能包含凭证字段");
        }
    }

    /**
     * 恢复已受约束的任务对象。
     *
     * @param value 持久化 JSON。
     * @return 对象数据。
     */
    public static Map<String, Object> map(String value) {
        try {
            return JSON.readValue(value, new TypeReference<Map<String, Object>>() {});
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "任务元数据无法恢复");
        }
    }

    /**
     * 计算不可逆摘要；租约只保存摘要。
     *
     * @param value 待编码内容。
     * @return SHA-256 十六进制。
     */
    public static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("摘要算法不可用");
        }
    }

    /**
     * 递归限制深度并阻止把秘密放入任务或断点。
     *
     * @param node 当前节点。
     * @param depth 当前深度。
     */
    private static void inspect(JsonNode node, int depth) {
        if (node == null || depth > 32) {
            throw new IllegalArgumentException();
        }
        if (node.isObject()) {
            node.fieldNames()
                    .forEachRemaining(
                            name -> {
                                if (Set.of(
                                                "secret",
                                                "password",
                                                "authorization",
                                                "apikey",
                                                "accesskey",
                                                "leasetoken")
                                        .contains(name.toLowerCase(Locale.ROOT))) {
                                    throw new IllegalArgumentException();
                                }
                            });
        }
        if (node.isContainerNode()) {
            node.forEach(child -> inspect(child, depth + 1));
        }
    }
}
