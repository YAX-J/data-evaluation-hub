package com.hub.core.enums;

/** 跨服务共享的权限名称；枚举不执行授权判断。 */
public enum Permission {

    /** 组织级创建项目权限。 */
    PROJECT_CREATE,
    /** 组织级账号管理权限。 */
    USER_MANAGE,
    /** 读取项目资源。 */
    PROJECT_READ,
    /** 管理项目及成员。 */
    PROJECT_MANAGE,
    /** 写入数据集。 */
    DATASET_WRITE,
    /** 写入加工定义及提交加工任务。 */
    PIPELINE_WRITE,
    /** 提交及管理评测任务。 */
    EVAL_WRITE,
    /** 人工评审投票。 */
    ARENA_REVIEW,
    /** 管理质量门禁。 */
    GATE_WRITE,
    /** 管理被测对象。 */
    SUT_WRITE,
    /** 管理项目插件登记。 */
    PLUGIN_MANAGE,
    /** 管理项目凭证。 */
    CREDENTIAL_MANAGE,
    /** 在项目任务中使用活动凭证引用。 */
    CREDENTIAL_USE
}
