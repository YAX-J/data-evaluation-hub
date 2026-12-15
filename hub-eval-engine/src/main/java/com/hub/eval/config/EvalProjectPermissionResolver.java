package com.hub.eval.config;

import com.hub.core.enums.Permission;
import com.hub.infra.security.ProjectPermissionResolver;
import java.util.regex.Pattern;

/** 评测服务项目路径的权限策略，按项目后的首个业务段选择写权限。 */
public final class EvalProjectPermissionResolver implements ProjectPermissionResolver {

    /** 仅精确的联机门禁入口由专用 CI 凭证认证，跳过用户会话授权。 */
    private static final Pattern GATE_WEBHOOK = Pattern.compile(
            "^/api/v1/projects/[A-Za-z0-9_-]{1,128}/gates/[A-Za-z0-9_-]{1,128}"
                    + "/webhooks/(gitlab|jenkins)/[A-Za-z0-9_-]{1,60}$");

    /**
     * 按业务域映射评测、门禁、被测对象、数据集与盲审权限。
     *
     * @param method HTTP 请求方法。
     * @param path 已校验的项目请求路径。
     * @return 所需权限；精确匹配的 POST 门禁回调返回 null 以交由 CI 凭证认证。
     */
    @Override
    public Permission resolve(String method, String path) {
        if ("POST".equals(method) && GATE_WEBHOOK.matcher(path).matches()) {
            return null;
        }

        boolean write = ProjectPermissionResolver.isWrite(method);
        String[] segments = path.split("/");
        String domain = segments.length > 5 ? segments[5] : "";

        if (domain.equals("arena")) {
            String resource = segments.length > 6 ? segments[6] : "";
            String operation = segments.length > 7 ? segments[7] : "";

            return resource.equals("next") || operation.equals("votes")
                    ? Permission.ARENA_REVIEW : Permission.EVAL_WRITE;
        }

        if (!write && domain.equals("evaluations") && segments.length == 8
                && segments[6].equals("operations") && segments[7].equals("backlog")) {
            return Permission.PROJECT_MANAGE;
        }

        if ("POST".equals(method) && domain.equals("evaluations") && segments.length == 9
                && segments[7].equals("evidence") && segments[8].equals("reviews")) {
            return Permission.ARENA_REVIEW;
        }

        if (!write) {
            return Permission.PROJECT_READ;
        }

        // 只按项目后的第一个业务段判定，资源 ID 恰好叫 arena 或 suts 不改变权限。
        if (domain.equals("gates") || domain.equals("gate-results")) {
            return Permission.GATE_WRITE;
        }

        if (domain.equals("suts")) {
            return Permission.SUT_WRITE;
        }

        if (domain.equals("evaluations") && segments.length > 7 && segments[7].equals("feedback")) {
            return Permission.DATASET_WRITE;
        }

        return Permission.EVAL_WRITE;
    }
}
