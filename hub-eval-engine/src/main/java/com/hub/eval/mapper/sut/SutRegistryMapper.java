package com.hub.eval.mapper.sut;

import java.util.Collection;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.vo.sut.SutRegistrationVO;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** 评测库内项目隔离的 SUT 版本仓库。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class SutRegistryMapper {

    /** 显式投影，避免把后续内部字段意外暴露。 */
    private static final String COLUMNS =
            "target_id, name, sut_version, adapter_id, endpoint, credential_ref, config, enabled, created_at";

    /** 参数化 JDBC 调用。 */
    private final NamedParameterJdbcTemplate jdbc;

    /** 运行配置 JSON。 */
    private final ObjectMapper json;

    /**
     * 在项目下新增不可原地修改的 SUT 版本。
     *
     * @param project 项目。
     * @param id 新登记标识。
     * @param request 已校验字段。
     * @return 已登记版本。
     */
    public SutRegistrationVO insert(String project, String id, SutRegistrationRequest request) {
        String sql = """
                INSERT INTO eval_targets (project_id, target_id, name, sut_version, adapter_id, endpoint, credential_ref, config)
                VALUES (:project, :id, :name, :version, :adapter, :endpoint, :credential, CAST(:config AS jsonb))
                RETURNING
                """ + COLUMNS;
        var parameters = new MapSqlParameterSource("project", project).addValue("id", id)
                .addValue("name", request.getName().strip()).addValue("version", request.getVersion().strip())
                .addValue("adapter", request.getAdapterId()).addValue("endpoint", request.getEndpoint().toASCIIString())
                .addValue("credential", request.getCredentialRef()).addValue("config", serialize(request.getConfig()));
        return jdbc.queryForObject(sql, parameters, this::read);
    }

    /**
     * 按项目与标识读取固定快照。
     *
     * @param project 项目。
     * @param id 版本登记标识。
     * @return 匹配记录。
     */
    public Optional<SutRegistrationVO> find(String project, String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM eval_targets WHERE project_id = :project AND target_id = :id",
                Map.of("project", project, "id", id), this::read).stream().findFirst();
    }

    /**
     * 批量读取项目内的目标快照，空页不访问数据库。
     *
     * @param project 项目。
     * @param ids 登记 ID。
     * @return 当前项目内存在的目标。
     */
    public List<SutRegistrationVO> findAll(String project, Collection<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM eval_targets WHERE project_id = :project AND target_id IN (:ids)",
                Map.of("project", project, "ids", ids), this::read);
    }

    /**
     * 分页列出项目版本，查询按字面子串匹配名称或版本。
     *
     * @param project 项目。
     * @param query 搜索文本。
     * @param offset 起始位置。
     * @param size 分页大小。
     * @return 项目版本。
     */
    public List<SutRegistrationVO> list(String project, String query, long offset, int size) {
        String sql = "SELECT " + COLUMNS + """
                 FROM eval_targets WHERE project_id = :project
                   AND (strpos(lower(name), lower(:query)) > 0 OR strpos(lower(sut_version), lower(:query)) > 0)
                 ORDER BY created_at DESC, target_id LIMIT :size OFFSET :offset
                """;
        return jdbc.query(sql, Map.of("project", project, "query", query, "size", size, "offset", offset), this::read);
    }

    /**
     * 计算匹配搜索条件的项目登记数。
     *
     * @param project 项目。
     * @param query 搜索文本。
     * @return 实际记录数。
     */
    public long count(String project, String query) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM eval_targets WHERE project_id = :project
                  AND (strpos(lower(name), lower(:query)) > 0 OR strpos(lower(sut_version), lower(:query)) > 0)
                """, Map.of("project", project, "query", query), Long.class);
    }

    /**
     * 切换同项目的登记可用性。
     *
     * @param project 项目。
     * @param id 版本登记标识。
     * @param enabled 是否启用。
     * @return 更新后的记录。
     */
    public Optional<SutRegistrationVO> setEnabled(String project, String id, boolean enabled) {
        return jdbc.query("""
                UPDATE eval_targets SET enabled = :enabled
                WHERE project_id = :project AND target_id = :id
                RETURNING
                """ + COLUMNS, Map.of("project", project, "id", id, "enabled", enabled), this::read).stream().findFirst();
    }

    /**
     * 将项目查询结果转换为公开快照。
     *
     * @param row 当前行。
     * @param number 行索引。
     * @return 安全登记信息。
     * @throws SQLException 存储配置不可读。
     */
    @SuppressWarnings("unchecked")
    private SutRegistrationVO read(ResultSet row, int number) throws SQLException {
        try {
            String endpoint = row.getString("endpoint");
            return SutRegistrationVO.builder()
                    .id(row.getString("target_id"))
                    .name(row.getString("name"))
                    .version(row.getString("sut_version"))
                    .adapterId(row.getString("adapter_id"))
                    .endpoint(endpoint == null ? null : URI.create(endpoint))
                    .credentialRef(row.getString("credential_ref"))
                    .config(json.readValue(row.getString("config"), Map.class))
                    .status(row.getBoolean("enabled") ? ManagedStatus.ACTIVE : ManagedStatus.DISABLED)
                    .createdAt(row.getObject("created_at", OffsetDateTime.class))
                    .build();
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new SQLException("被测对象配置不可读");
        }
    }

    /**
     * 编码已校验的运行配置。
     *
     * @param config 运行配置。
     * @return JSON。
     */
    private String serialize(Map<String, Object> config) {
        try {
            return json.writeValueAsString(config);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("被测对象配置不可编码");
        }
    }
}
