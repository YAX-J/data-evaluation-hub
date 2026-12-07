package com.hub.controlplane.converter.project;

import com.hub.controlplane.entity.project.ProjectAuditEntity;
import com.hub.controlplane.entity.project.ProjectEntity;
import com.hub.controlplane.entity.project.ProjectMemberEntity;
import com.hub.core.bo.project.ProjectRow;
import com.hub.core.enums.ProjectRole;
import com.hub.core.vo.project.AuditEventVO;
import com.hub.core.vo.project.MemberVO;
import java.util.List;
import java.util.Optional;

/** 项目、成员和审计数据库实体到公共载体的转换。 */
public final class ProjectConverter {

    /** 无状态转换器不允许实例化。 */
    private ProjectConverter() {}

    /**
     * 恢复内部项目载体。
     *
     * @param entity 数据库实体。
     * @return 内部项目。
     */
    public static ProjectRow row(ProjectEntity entity) {
        return new ProjectRow(
                entity.getId(),
                entity.getName(),
                entity.getDescription(),
                entity.getCreatedAt(),
                entity.getRole() == null ? null : ProjectRole.valueOf(entity.getRole()),
                entity.isArchived());
    }

    /**
     * 保留项目不存在的查询语义。
     *
     * @param entity 数据库结果。
     * @return 内部项目或空。
     */
    public static Optional<ProjectRow> row(Optional<ProjectEntity> entity) {
        return entity.map(ProjectConverter::row);
    }

    /**
     * 转换稳定分页的项目查询结果。
     *
     * @param entities 项目实体页。
     * @return 内部项目页。
     */
    public static List<ProjectRow> rows(List<ProjectEntity> entities) {
        return entities.stream().map(ProjectConverter::row).toList();
    }

    /**
     * 转换成员的安全元数据投影。
     *
     * @param entities 实际成员页。
     * @return 不含密码哈希的成员视图。
     */
    public static List<MemberVO> members(List<ProjectMemberEntity> entities) {
        return entities.stream()
                .map(
                        entity ->
                                new MemberVO(
                                        entity.getSubjectId(),
                                        entity.getName(),
                                        entity.getEmail(),
                                        ProjectRole.valueOf(entity.getRole())))
                .toList();
    }

    /**
     * 转换不可改写的审计元数据。
     *
     * @param entities 审计页。
     * @return 审计视图。
     */
    public static List<AuditEventVO> audits(List<ProjectAuditEntity> entities) {
        return entities.stream()
                .map(
                        entity ->
                                new AuditEventVO(
                                        entity.getId(),
                                        entity.getProjectId(),
                                        entity.getSubjectId(),
                                        entity.getAction(),
                                        entity.getResourceId(),
                                        entity.getCreatedAt()))
                .toList();
    }

    /**
     * 将内部项目转换为数据库实体，供持久层边界使用。
     *
     * @param value 内部项目。
     * @return 数据库实体。
     */
    public static ProjectEntity entity(ProjectRow value) {
        return new ProjectEntity(
                value.getId(),
                value.getName(),
                value.getDescription(),
                value.getCreatedAt(),
                value.isArchived(),
                value.getRole() == null ? null : value.getRole().name());
    }
}
