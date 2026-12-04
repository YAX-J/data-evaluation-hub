package com.hub.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.auth.LoginRequest;
import com.hub.core.dto.project.MemberWriteRequest;
import com.hub.core.dto.project.ProjectWriteRequest;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.dto.project.QuotaWriteRequest;
import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import jakarta.validation.Validation;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;

/** F2.1 公共数据契约测试，验证四角色、请求约束及凭证不参与输出。 */
class GovernanceContractTest {

    /** JSON 往返映射器。 */
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 所有请求支持普通 JavaBean JSON 恢复，旧角色不能进入新接口。
     *
     * @throws Exception JSON 恢复失败。
     */
    @Test
    void restoresJavaBeansAndRejectsLegacyRoleNames() throws Exception {
        var request =
                mapper.readValue(
                        "{\"email\":\"user@example.test\",\"role\":\"EVALUATOR\"}",
                        MemberWriteRequest.class);
        assertEquals(ProjectRole.EVALUATOR, request.getRole());
        assertEquals(
                request,
                mapper.readValue(mapper.writeValueAsString(request), MemberWriteRequest.class));
        assertThrows(
                Exception.class,
                () ->
                        mapper.readValue(
                                "{\"email\":\"user@example.test\",\"role\":\"EDITOR\"}",
                                MemberWriteRequest.class));
    }

    /**
     * 密码只写入请求，不进入日志文本或 JSON 输出，内部密码哈希也不序列化。
     *
     * @throws Exception JSON 序列化失败。
     */
    @Test
    void credentialsAreWriteOnlyAndExcludedFromLogs() throws Exception {
        var request =
                mapper.readValue(
                        "{\"username\":\"user\",\"password\":\"private-password\"}",
                        LoginRequest.class);
        assertEquals("private-password", request.getPassword());
        assertFalse(request.toString().contains("private-password"));
        assertFalse(mapper.writeValueAsString(request).contains("private-password"));
        var user = UserAccount.builder().id("u").passwordHash("private-hash").build();
        assertFalse(user.toString().contains("private-hash"));
        assertFalse(mapper.writeValueAsString(user).contains("private-hash"));
    }

    /** 空字段、空角色、负数与超出前端安全整数范围均在请求校验时拒绝。 */
    @Test
    void validatesNullAndBoundaryFields() {
        try (var factory =
                Validation.byDefaultProvider()
                        .configure()
                        .messageInterpolator(new ParameterMessageInterpolator())
                        .buildValidatorFactory()) {
            var validator = factory.getValidator();
            assertFalse(validator.validate(new ProjectWriteRequest(" ", "")).isEmpty());
            assertFalse(
                    validator
                            .validate(new MemberWriteRequest("user@example.test", null))
                            .isEmpty());
            assertFalse(validator.validate(new QuotaWriteRequest(null, 1L)).isEmpty());
            assertFalse(validator.validate(new QuotaWriteRequest(-1L, 1L)).isEmpty());
            assertFalse(validator.validate(new QuotaWriteRequest(Long.MAX_VALUE, 1L)).isEmpty());
            assertTrue(validator.validate(new QuotaWriteRequest(0L, 0L)).isEmpty());
            assertFalse(
                    validator
                            .validate(
                                    new QuotaReservationRequest("", 0L, 0L, Permission.EVAL_WRITE))
                            .isEmpty());
            assertFalse(validator.validate(new QuotaSettlementRequest(0L, -1L)).isEmpty());
            assertFalse(validator.validate(new LoginRequest("", null)).isEmpty());
        }
    }
}
