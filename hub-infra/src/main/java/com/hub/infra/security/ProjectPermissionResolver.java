package com.hub.infra.security;

import com.hub.core.enums.Permission;
import java.util.Set;

/** 将本服务的请求路径映射为控制面项目权限，具体业务判定由各服务提供。 */
@FunctionalInterface
public interface ProjectPermissionResolver {

    /** 只读 HTTP 方法，其余方法都按修改操作校验写权限并传递 CSRF。 */
    Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    /**
     * 解析当前请求所需的项目权限。
     *
     * @param method HTTP 请求方法。
     * @param path 已通过项目路径格式校验的请求路径。
     * @return 所需项目权限；返回 null 表示该入口跳过项目授权，交由服务自身认证。
     */
    Permission resolve(String method, String path);

    /**
     * 判断请求方法是否属于修改操作。
     *
     * @param method HTTP 请求方法。
     * @return 非 GET、HEAD、OPTIONS 方法返回 true。
     */
    static boolean isWrite(String method) {
        return !READ_METHODS.contains(method);
    }
}
