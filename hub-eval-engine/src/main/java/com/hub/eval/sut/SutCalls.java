package com.hub.eval.sut;

import com.hub.core.exception.SutInvocationException;
import java.util.function.Supplier;

/** 对可安全重试的下游限流和不可用响应执行有界退避。 */
final class SutCalls {

    /** 禁止实例化。 */
    private SutCalls() {}

    /**
     * 最多执行三次请求，其他下游失败直接作为样本级错误。
     *
     * @param attempt 一次完整调用。
     * @param <T> 结果类型。
     * @return 调用结果。
     */
    static <T> T retry(Supplier<T> attempt) {
        for (int index = 0; ; index++) {
            try {
                return attempt.get();
            } catch (SutInvocationException exception) {
                if (!exception.isRetryable() || index == 2) {
                    throw exception;
                }
                try {
                    Thread.sleep(100L << index);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw failure("SUT_INTERRUPTED");
                }
            }
        }
    }

    /**
     * 生成不会附带敏感下游内容的固定错误。
     *
     * @param code 样本级错误。
     * @return 安全异常。
     */
    static SutInvocationException failure(String code) {
        return new SutInvocationException(code,
                code.equals("SUT_RATE_LIMITED") || code.equals("SUT_UNAVAILABLE"), "被测服务推理失败");
    }
}
