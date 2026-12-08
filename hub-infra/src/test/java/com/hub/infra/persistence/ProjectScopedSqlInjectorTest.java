package com.hub.infra.persistence;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.baomidou.mybatisplus.core.metadata.TableInfo;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

/** 验证共享 SQL 注入器不注册任何无项目条件的默认语句。 */
class ProjectScopedSqlInjectorTest {

    /** 默认 CRUD 方法列表必须为空，误用时在访问数据库前失败关闭。 */
    @Test
    void exposesNoInheritedCrudMethods() {
        var injector = new ProjectScopedSqlInjector();
        var methods =
                injector.getMethodList(
                        mock(Configuration.class),
                        Object.class,
                        mock(TableInfo.class));
        assertTrue(methods.isEmpty());
    }
}
