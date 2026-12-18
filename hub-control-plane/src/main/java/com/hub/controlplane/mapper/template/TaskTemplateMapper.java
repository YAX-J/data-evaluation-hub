package com.hub.controlplane.mapper.template;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 项目内模板版本存储。 */
public interface TaskTemplateMapper {

    /**
     * 按名称与版本精确查询，省略两者查询本项目列表。
     *
     * @param project 项目。
     * @param id 名称。
     * @param version 版本。
     * @return 带发布状态的快照。
     */
    @Select("""
            SELECT jsonb_build_object('snapshot', snapshot, 'published', published, 'builtin', false)::text
            FROM task_templates WHERE project_id = #{project}
              AND (CAST(#{id} AS text) IS NULL OR (template_id = #{id} AND version = #{version}))
            ORDER BY template_id, version DESC
            """)
    List<String> read(@Param("project") String project, @Param("id") String id, @Param("version") String version);

    /**
     * 创建版本，禁止同键覆盖。
     *
     * @param project 项目。
     * @param id 名称。
     * @param version 版本。
     * @param body 快照。
     * @return 插入数。
     */
    @Insert("""
            INSERT INTO task_templates(project_id, template_id, version, snapshot)
            VALUES (#{project}, #{id}, #{version}, CAST(#{body} AS jsonb)) ON CONFLICT DO NOTHING
            """)
    int insert(@Param("project") String project, @Param("id") String id,
            @Param("version") String version, @Param("body") String body);

    /**
     * 原子发布。
     *
     * @param project 项目。
     * @param id 名称。
     * @param version 版本。
     * @return 发布数。
     */
    @Update("""
            UPDATE task_templates SET published = true
            WHERE project_id = #{project} AND template_id = #{id} AND version = #{version} AND NOT published
            """)
    int publish(@Param("project") String project, @Param("id") String id, @Param("version") String version);
}
