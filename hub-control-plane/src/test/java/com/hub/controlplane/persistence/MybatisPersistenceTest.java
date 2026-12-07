package com.hub.controlplane.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.hub.controlplane.config.ProjectScopedSqlInjector;
import com.hub.controlplane.converter.credential.CredentialConverter;
import com.hub.controlplane.entity.credential.CredentialEntity;
import com.hub.controlplane.entity.dataset.DatasetSampleIndexEntity;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.core.enums.TaskType;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.apache.ibatis.binding.BindingException;
import org.apache.ibatis.mapping.ResultSetType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** 验证真实 MyBatis 语句装配、项目边界、绑定参数及大数据集游标配置。 */
class MybatisPersistenceTest {

    /** 无数据库连接的真实映射工厂。 */
    private static SqlSessionFactory factory;

    /** 不应被语句元数据检查或失败关闭的通用 CRUD 使用的数据源。 */
    private static DataSource source;

    /**
     * 使用生产 XML 和注入策略构造真实映射工厂，提前暴露映射错误。
     *
     * @throws Exception XML 装配失败。
     */
    @BeforeAll
    static void configure() throws Exception {
        source = mock(DataSource.class);
        var bean = new MybatisSqlSessionFactoryBean();
        bean.setDataSource(source);
        bean.setConfiguration(new MybatisConfiguration());
        bean.setGlobalConfig(
                new GlobalConfig()
                        .setBanner(false)
                        .setSqlInjector(new ProjectScopedSqlInjector())
                        .setDbConfig(new GlobalConfig.DbConfig()));
        bean.setMapperLocations(
                new PathMatchingResourcePatternResolver()
                        .getResources("classpath*:mapper/**/*.xml"));
        factory = bean.getObject();
    }

    /** 无项目条件的继承 CRUD 必须在接触数据库前拒绝执行。 */
    @Test
    void inheritedCrudFailsBeforeOpeningConnection() {
        var configuration = factory.getConfiguration();
        assertFalse(configuration.hasStatement(DatasetMapper.class.getName() + ".selectById"));

        try (var session = factory.openSession()) {
            assertThrows(
                    BindingException.class,
                    () ->
                            session.getMapper(DatasetMapper.class)
                                    .selectById("other-project-version"));
        }
        verifyNoInteractions(source);
    }

    /** 指纹遍历使用向前游标和五百行抓取，不将结果转换成集合。 */
    @Test
    void fingerprintUsesTransactionalForwardCursor() {
        var statement =
                factory.getConfiguration()
                        .getMappedStatement(DatasetMapper.class.getName() + ".fingerprintRows");
        assertEquals(500, statement.getFetchSize());
        assertEquals(ResultSetType.FORWARD_ONLY, statement.getResultSetType());
        var bound = statement.getBoundSql(Map.of("projectId", "project", "versionId", "version"));
        assertTrue(bound.getSql().contains("COLLATE \"C\""));
        assertEquals(
                List.of("projectId", "versionId"),
                bound.getParameterMappings().stream().map(value -> value.getProperty()).toList());
    }

    /** 千条样本写入的参数量有界，并对每一行明确绑定项目和版本。 */
    @Test
    void thousandSamplesUseBoundedParameterizedInsert() {
        var samples =
                IntStream.range(0, 1000)
                        .mapToObj(
                                index ->
                                        DatasetSampleIndexEntity.builder()
                                                .sampleId("sample-" + index)
                                                .ordinal(index)
                                                .split("TRAIN")
                                                .contentHash("hash")
                                                .shardIndex(0)
                                                .rowIndex(index)
                                                .build())
                        .toList();
        var bound =
                factory.getConfiguration()
                        .getMappedStatement(DatasetMapper.class.getName() + ".append")
                        .getBoundSql(
                                Map.of(
                                        "projectId",
                                        "project",
                                        "versionId",
                                        "version",
                                        "samples",
                                        samples));
        assertEquals(8000, bound.getParameterMappings().size());
        assertEquals(
                1000,
                bound.getParameterMappings().stream()
                        .filter(value -> value.getProperty().equals("projectId"))
                        .count());
        assertFalse(bound.getSql().contains("sample-999"));
    }

    /** 队列保留项目互斥与优先级，任务类型只以绑定参数展开。 */
    @Test
    void queueRetainsSkipLockedAndRejectsEmptyTypeSet() {
        var statement =
                factory.getConfiguration()
                        .getMappedStatement(
                                "com.hub.controlplane.mapper.task.TaskMapper.candidate");
        var bound = statement.getBoundSql(Map.of("types", List.of(TaskType.DATASET_IMPORT)));
        var sql = bound.getSql().replaceAll("\\s+", " ");
        assertTrue(sql.contains("ORDER BY t.priority DESC,t.created_at,t.task_id"));
        assertTrue(sql.contains("LIMIT 1 FOR UPDATE OF p SKIP LOCKED"));
        assertEquals(1, bound.getParameterMappings().size());
        assertTrue(statement.getBoundSql(Map.of("types", List.of())).getSql().contains("FALSE"));
    }

    /** 凭证列表及元数据查询不读取密文字段，返回视图固定使用八位掩码。 */
    @Test
    void credentialMetadataNeverReadsOrReturnsCiphertext() {
        for (var name : List.of("list", "metadata")) {
            var bound =
                    factory.getConfiguration()
                            .getMappedStatement(
                                    "com.hub.controlplane.mapper.credential.CredentialMapper."
                                            + name)
                            .getBoundSql(
                                    Map.of(
                                            "projectId",
                                            "project",
                                            "id",
                                            "id",
                                            "limit",
                                            10,
                                            "offset",
                                            0));
            assertFalse(bound.getSql().contains("ciphertext"));
            assertFalse(bound.getSql().contains("iv"));
            assertFalse(bound.getSql().contains("SELECT *"));
        }
        var entity =
                CredentialEntity.builder()
                        .id("credential")
                        .name("name")
                        .description("")
                        .kind("API_KEY")
                        .status("ACTIVE")
                        .revision(1)
                        .iv(new byte[] {1})
                        .ciphertext(new byte[] {2})
                        .build();
        assertEquals("********", CredentialConverter.metadata(entity).getMask());
    }
}
