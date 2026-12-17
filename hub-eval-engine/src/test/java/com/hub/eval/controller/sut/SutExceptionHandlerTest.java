package com.hub.eval.controller.sut;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import feign.FeignException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 控制面响应只提供受约束的错误码，不得将上游正文带入评测响应。 */
class SutExceptionHandlerTest {

    /** 评测接口统一错误处理器。 */
    private final SutExceptionHandler handler = new SutExceptionHandler();

    /**
     * 验证评测引用拒绝原因与状态一一对应。
     *
     * @param code 约定的控制面错误码。
     * @param hint 本地提示必须包含的原因。
     */
    @ParameterizedTest
    @CsvSource({
        "EVALUATION_SPLIT_INVALID,TRAIN",
        "DATASET_VERSION_NOT_READY,已发布",
        "LEAKAGE_SCAN_REQUIRED,防泄漏扫描",
        "PRIVACY_EVIDENCE_REQUIRED,隐私证据"
    })
    void mapsKnownConflicts(String code, String hint) {
        var response = handler.remote(remote(409,
                "{\"code\":\"" + code + "\",\"message\":\"secret\",\"traceId\":\"secret\"}"));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().getCode()).isEqualTo(code);
        assertThat(response.getBody().getMessage()).contains(hint).doesNotContain("secret");
        assertThat(response.getBody().getTraceId()).isNotEqualTo("secret");
    }

    /** 故障响应即使包含业务码也不能伪装成普通业务冲突。 */
    @Test
    void unavailableRemainsUnavailable() {
        var response = handler.remote(remote(503, "{\"code\":\"EVALUATION_SPLIT_INVALID\",\"message\":\"secret\"}"));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody().getCode()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(response.getBody().getMessage()).contains("暂不可用").doesNotContain("secret");
    }

    /** 畸形、未知、重复、空白或超限正文都不能透传或触发专用提示。 */
    @Test
    void ignoresUntrustedBodies() {
        for (String body : new String[] {null, "", "secret", "{\"code\":\"secret\"}",
                "{\"code\":\"EVALUATION_SPLIT_INVALID\",\"code\":\"secret\"}",
                "{\"code\":\"LEAKAGE_SCAN_REQUIRED\"}" + " ".repeat(4096)}) {
            var response = handler.remote(remote(409, body));
            assertThat(response.getStatusCode().value()).isEqualTo(409);
            assertThat(response.getBody().getCode()).isEqualTo("CONTROL_PLANE_REJECTED");
            assertThat(response.getBody().getMessage()).doesNotContain("secret");
        }
    }

    /**
     * 模拟不同状态和正文的 Feign 异常。
     *
     * @param status 上游状态。
     * @param body 不可信正文。
     * @return 异常。
     */
    private FeignException remote(int status, String body) {
        var failure = mock(FeignException.class);
        when(failure.status()).thenReturn(status);
        when(failure.contentUTF8()).thenReturn(body);
        return failure;
    }
}
