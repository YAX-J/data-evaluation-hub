package com.hub.eval.evaluator.judge;

import com.hub.core.dto.eval.RubricDefinition;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/** 解析固定版本的内置或项目自定义裁判量表。 */
@Service
@RequiredArgsConstructor
public class RubricCatalog {

    /** 内置量表文案随应用固定版本发布。 */
    private static final Map<String, String> BUILT_INS = Map.of(
            "context-relevance", "衡量检索上下文与问题的相关性。无关、冲突或冗余材料应扣分。",
            "faithfulness", "检查每个可验证断言是否由检索上下文支持。无依据或矛盾的断言应扣分。",
            "answer-completeness", "检查答案是否覆盖问题的全部要求及参考答案的关键点。",
            "agent-task-completion", "结合问题、参考预期、最终回复与工具轨迹摘要，检查 Agent 是否通过真实有效的工具步骤完成任务；编造未执行工具结果、错误步骤未恢复或无效循环应扣分。");

    /** 项目量表仓库使用评测服务专用数据库。 */
    private final ObjectProvider<NamedParameterJdbcTemplate> jdbc;

    /**
     * 读取固定版本，优先通过保留标识读取内置量表。
     *
     * @param project 项目。
     * @param id 量表标识。
     * @param version 固定版本。
     * @return 本项目或内置量表。
     */
    public RubricDefinition require(String project, String id, String version) {
        if (BUILT_INS.containsKey(id) && version.equals("1")) {
            return new RubricDefinition(id, version, id, BUILT_INS.get(id));
        }
        return database().query("""
                SELECT rubric_id, version, name, instructions FROM evaluation_rubrics
                WHERE project_id = :project AND rubric_id = :id AND version = :version
                """, Map.of("project", project, "id", id, "version", version),
                (row, index) -> new RubricDefinition(row.getString(1), row.getString(2), row.getString(3), row.getString(4)))
                .stream().findFirst().orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "量表版本不存在"));
    }

    /**
     * 在项目中新增不可变版本。
     *
     * @param project 项目。
     * @param definition 通过接口校验的量表。
     * @return 固定量表。
     */
    public RubricDefinition publish(String project, RubricDefinition definition) {
        if (BUILT_INS.containsKey(definition.getId())) {
            throw new HubException(ErrorCode.CONFLICT, "量表标识由内置模板保留");
        }
        try {
            database().update("""
                    INSERT INTO evaluation_rubrics (project_id, rubric_id, version, name, instructions)
                    VALUES (:project, :id, :version, :name, :instructions)
                    """, Map.of("project", project, "id", definition.getId(), "version", definition.getVersion(),
                    "name", definition.getName(), "instructions", definition.getInstructions()));
            return definition;
        } catch (DuplicateKeyException exception) {
            throw new HubException(ErrorCode.CONFLICT, "量表版本已发布");
        }
    }

    /**
     * 列出内置量表与项目版本。
     *
     * @param project 当前项目。
     * @return 量表列表。
     */
    public List<RubricDefinition> list(String project) {
        var result = new ArrayList<RubricDefinition>();
        BUILT_INS.keySet().stream().sorted().forEach(id -> result.add(require(project, id, "1")));
        result.addAll(database().query("""
                SELECT rubric_id, version, name, instructions FROM evaluation_rubrics
                WHERE project_id = :project ORDER BY rubric_id, version LIMIT 200
                """, Map.of("project", project),
                (row, index) -> new RubricDefinition(row.getString(1), row.getString(2), row.getString(3), row.getString(4))));
        return result;
    }

    /**
     * 取得真实评测仓库。
     *
     * @return 参数化 JDBC。
     */
    private NamedParameterJdbcTemplate database() {
        var connection = jdbc.getIfAvailable();
        if (connection == null) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "项目量表仓库不可用");
        }
        return connection;
    }
}
