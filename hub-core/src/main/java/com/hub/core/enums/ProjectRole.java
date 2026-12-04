package com.hub.core.enums;

/** 项目成员角色；权限矩阵由控制面业务服务执行。 */
public enum ProjectRole {

    /** 管理项目、成员、配额和全部项目业务。 */
    PROJECT_ADMIN,
    /** 开发数据、流水线、被测对象及评测任务。 */
    DEVELOPER,
    /** 提交评测、参与人工评审并读取项目资产。 */
    EVALUATOR,
    /** 只读访问已授权项目。 */
    VIEWER
}
