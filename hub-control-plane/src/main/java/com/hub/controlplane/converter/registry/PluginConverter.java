package com.hub.controlplane.converter.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.entity.registry.PluginEntity;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.PluginExecutionService;
import com.hub.core.exception.HubException;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import com.hub.core.vo.registry.PluginVO;
import java.util.List;
import java.util.Optional;

/** 插件数据库实体与公共不可变契约的转换，不执行登记或状态业务。 */
public final class PluginConverter {

    /** 无状态转换器不允许实例化。 */
    private PluginConverter() {}

    /** 描述符只包含冻结契约和受限 JSON Schema，无外部类型解析。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 恢复不可变描述及现有状态，转换异常不回显数据库正文。
     *
     * @param entity 当前数据库实体。
     * @return 原接口插件视图。
     */
    public static PluginVO view(PluginEntity entity) {
        try {
            var descriptor = JSON.readValue(entity.getDescriptor(), PluginDescriptor.class);
            return new PluginVO(
                    entity.getId(),
                    PluginExecutionService.valueOf(entity.getExecutionService()),
                    descriptor.getPluginId(),
                    descriptor.getVersion(),
                    descriptor.getName(),
                    descriptor.getDescription(),
                    descriptor.getKind(),
                    descriptor.getCapability(),
                    descriptor.getConfigSchema(),
                    entity.getFingerprint(),
                    ManagedStatus.valueOf(entity.getStatus()),
                    entity.getRevision(),
                    entity.getCreatedAt(),
                    entity.getUpdatedAt());
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "插件快照不可用");
        }
    }

    /**
     * 转换真实查询结果，保留不存在的语义。
     *
     * @param entity 查询结果。
     * @return 视图或空。
     */
    public static Optional<PluginVO> view(Optional<PluginEntity> entity) {
        return entity.map(PluginConverter::view);
    }

    /**
     * 转换稳定分页结果。
     *
     * @param entities 当前页实体。
     * @return 原有视图页。
     */
    public static List<PluginVO> views(List<PluginEntity> entities) {
        return entities.stream().map(PluginConverter::view).toList();
    }

    /**
     * 准备已经业务校验的冻结插件实体。
     *
     * @param projectId 经过授权的项目。
     * @param id 业务生成的标识。
     * @param entry 实际运行目录条目。
     * @return 带显式标识的数据库实体。
     */
    public static PluginEntity entity(
            String projectId,
            String id,
            PluginCatalogEntryVO entry) {
        try {
            var descriptor = entry.getDescriptor();
            return PluginEntity.builder()
                    .id(id)
                    .projectId(projectId)
                    .executionService(entry.getExecutionService().name())
                    .kind(descriptor.getKind().name())
                    .pluginId(descriptor.getPluginId())
                    .version(descriptor.getVersion())
                    .name(descriptor.getName())
                    .descriptor(JSON.writeValueAsString(descriptor))
                    .fingerprint(entry.getFingerprint())
                    .build();
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "插件快照保存失败");
        }
    }
}
