package com.hub.controlplane.config;

import com.baomidou.mybatisplus.core.injector.AbstractMethod;
import com.baomidou.mybatisplus.core.injector.DefaultSqlInjector;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import java.util.List;
import org.apache.ibatis.session.Configuration;

/** 只允许显式声明的 SQL，防止继承的无项目条件 CRUD 绕过项目隔离。 */
public final class ProjectScopedSqlInjector extends DefaultSqlInjector {

    /**
     * 不注册不带项目边界的默认语句；所有生产访问必须使用 XML 自定义方法。
     *
     * @param configuration 当前 MyBatis 配置。
     * @param mapperClass 当前 Mapper 类型。
     * @param tableInfo 本服务实体映射信息。
     * @return 空的默认方法列表，误用默认 CRUD 时在执行 SQL 前失败关闭。
     */
    @Override
    public List<AbstractMethod> getMethodList(
            Configuration configuration,
            Class<?> mapperClass,
            TableInfo tableInfo) {
        return List.of();
    }
}
