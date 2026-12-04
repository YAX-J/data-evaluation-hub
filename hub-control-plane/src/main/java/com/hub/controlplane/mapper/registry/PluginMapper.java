package com.hub.controlplane.mapper.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.PluginExecutionService;
import com.hub.core.exception.HubException;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import com.hub.core.vo.registry.PluginVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 插件持久化仅操作控制面项目快照。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class PluginMapper {

    /** 控制面数据源。 */
    private final JdbcTemplate jdbc;

    /** 共享序列化配置。 */
    private final ObjectMapper json;

    /**
     * 项目目录分页。
     *
     * @param project 项目。
     * @param query 名称子串。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 冻结快照视图。
     */
    public List<PluginVO> list(
            String project,
            String query,
            int limit,
            long offset) {
        return jdbc.query(
                """
                    SELECT *
                    FROM project_plugins
                    WHERE project_id=?
                    AND position(lower(?) in lower(name))>0
                    ORDER BY created_at DESC,id
                    LIMIT ?
                    OFFSET ?\
                    """,
                this::view,
                project,
                query,
                limit,
                offset);
    }

    /**
     * 统计项目结果数。
     *
     * @param project 项目。
     * @param query 名称。
     * @return 结果数。
     */
    public long count(String project, String query) {
        return jdbc.queryForObject(
                """
                    SELECT count(*)
                    FROM project_plugins
                    WHERE project_id=?
                    AND position(lower(?) in lower(name))>0\
                    """,
                Long.class,
                project,
                query);
    }

    /**
     * 限定项目读取，禁止借其他项目引用读快照。
     *
     * @param project 项目。
     * @param id 登记引用。
     * @return 项目快照。
     */
    public PluginVO find(String project, String id) {
        return jdbc
                .query(
                        "SELECT * FROM project_plugins WHERE project_id=? AND id=?",
                        this::view,
                        project,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "插件登记不存在"));
    }

    /**
     * 插入不可变快照，不支持覆盖原登记。
     *
     * @param project 项目。
     * @param id 登记引用。
     * @param entry 已验证目录项。
     */
    public void insert(
            String project,
            String id,
            PluginCatalogEntryVO entry) {
        var descriptor = entry.getDescriptor();

        try {
            jdbc.update(
                    """
                        INSERT INTO project_plugins(id,project_id,execution_service,kind,plugin_id,
                        version,name,descriptor,fingerprint,status)
                        VALUES (?,?,?,?,?,?,?,?::jsonb,?,'ACTIVE')\
                        """,
                    id,
                    project,
                    entry.getExecutionService().name(),
                    descriptor.getKind().name(),
                    descriptor.getPluginId(),
                    descriptor.getVersion(),
                    descriptor.getName(),
                    json.writeValueAsString(descriptor),
                    entry.getFingerprint());
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "插件快照保存失败");
        }
    }

    /**
     * 只更新状态及修订号，数据库同时保护元信息不可变。
     *
     * @param project 项目。
     * @param id 引用。
     * @param status 新状态。
     * @param revision 期望修订。
     */
    public void status(
            String project,
            String id,
            ManagedStatus status,
            long revision) {
        int changed =
                jdbc.update(
                        """
                            UPDATE project_plugins
                            SET status=?,revision=revision+1,updated_at=now()
                            WHERE project_id=?
                            AND id=?
                            AND revision=?\
                            """,
                        status.name(),
                        project,
                        id,
                        revision);

        if (changed != 1) {
            throw new HubException(ErrorCode.CONFLICT, "插件状态已变化，请刷新后重试");
        }
    }

    /**
     * 恢复冻结契约及可变状态。
     *
     * @param rs 数据行。
     * @param index 行号。
     * @return 登记视图。
     * @throws SQLException 读取失败。
     */
    private PluginVO view(ResultSet rs, int index) throws SQLException {
        try {
            var descriptor = json.readValue(rs.getString("descriptor"), PluginDescriptor.class);
            return new PluginVO(
                    rs.getString("id"),
                    PluginExecutionService.valueOf(rs.getString("execution_service")),
                    descriptor.getPluginId(),
                    descriptor.getVersion(),
                    descriptor.getName(),
                    descriptor.getDescription(),
                    descriptor.getKind(),
                    descriptor.getCapability(),
                    descriptor.getConfigSchema(),
                    rs.getString("fingerprint"),
                    ManagedStatus.valueOf(rs.getString("status")),
                    rs.getLong("revision"),
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class));
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "插件快照不可用");
        }
    }
}
