package com.hub.pipeline.config;

import com.hub.core.enums.Permission;
import com.hub.infra.security.ProjectPermissionResolver;

/** 流水线项目路径的权限策略：读请求要求项目读取，写请求要求加工写入。 */
public final class PipelineProjectPermissionResolver implements ProjectPermissionResolver {

    /**
     * 按请求方法选择流水线所需项目权限。
     *
     * @param method HTTP 请求方法。
     * @param path 已校验的项目请求路径，本服务不按业务子域细分。
     * @return 读请求返回项目读取权限，写请求返回加工写入权限。
     */
    @Override
    public Permission resolve(String method, String path) {
        if (ProjectPermissionResolver.isWrite(method)) {
            return Permission.PIPELINE_WRITE;
        }

        return Permission.PROJECT_READ;
    }
}
