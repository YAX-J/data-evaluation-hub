package com.hub.controlplane.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.hub.infra.persistence.ProjectScopedSqlInjector;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 仅在真实中间件模式扫描本服务 Mapper，无数据源的本地模式不装配 ORM。 */
@Configuration(proxyBeanMethods = false)
@Profile("middleware")
@MapperScan("com.hub.controlplane.mapper")
public class MybatisPlusConfiguration {

    /**
     * 禁止由通用主键 CRUD 暗中读取或更新其他项目的行。
     *
     * @return 仅使用显式 SQL 的注入策略。
     */
    @Bean
    public ProjectScopedSqlInjector projectScopedSqlInjector() {
        return new ProjectScopedSqlInjector();
    }

    /**
     * 注册 PostgreSQL 分页插件，自定义带锁及游标 SQL 保留原有数据库语义。
     *
     * @return 当前服务使用的 ORM 拦截器。
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        var interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));

        return interceptor;
    }
}
