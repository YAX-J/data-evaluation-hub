package com.hub.controlplane.service.auth;

import java.util.Set;

/**
 * 控制面内部接口的最小权限范围，显式声明每个协议族允许的调用方。
 *
 * <p>范围只收紧、不放宽：调用方即使持有合法密钥，也必须在对应控制器入口声明匹配的范围，
 * 避免某一把服务密钥被用于其业务域之外的内部接口。
 */
public enum InternalScope {

    /** 用户会话与项目权限校验、配额预占及结算；两个服务都需要代用户发起。 */
    AUTHORIZATION(InternalCaller.PIPELINE, InternalCaller.EVAL_ENGINE),

    /** 配额预占和结算；两个服务的同步提交链路都需要。 */
    QUOTA(InternalCaller.PIPELINE, InternalCaller.EVAL_ENGINE),

    /** 异步任务领取、心跳、断点与终态回报；两个 Worker 共用租约协议。 */
    TASK_WORKER(InternalCaller.PIPELINE, InternalCaller.EVAL_ENGINE),

    /** 流水线提交、校验、输入、分片、完成与终态协议；只属于加工服务。 */
    PIPELINE_PROTOCOL(InternalCaller.PIPELINE),

    /** 套件或门禁绑定已发布版本时的评测引用校验；只属于评测引擎。 */
    EVALUATION_REFERENCE(InternalCaller.EVAL_ENGINE),

    /** 评测报告源样本、完成子任务、门禁证据与难例回流；只属于评测引擎。 */
    EVALUATION_REPORTING(InternalCaller.EVAL_ENGINE),

    /** 推理提交与租约样本读取；只属于评测引擎。 */
    INFERENCE(InternalCaller.EVAL_ENGINE),

    /** 项目插件与凭证引用校验；调用证据只出现在评测引擎。 */
    REFERENCE(InternalCaller.EVAL_ENGINE);

    /** 当前范围允许的调用方集合。 */
    private final Set<InternalCaller> callers;

    /**
     * 创建范围并冻结允许的调用方。
     *
     * @param callers 至少一个允许的调用方。
     */
    InternalScope(InternalCaller... callers) {
        this.callers = Set.of(callers);
    }

    /**
     * 判断调用方是否属于当前范围。
     *
     * @param caller 已完成密钥校验的调用方。
     * @return 允许时为真。
     */
    public boolean allows(InternalCaller caller) {
        return caller != null && callers.contains(caller);
    }
}
