package com.hub.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.exception.HubException;
import com.hub.core.vo.system.ServiceHealthVO;
import org.junit.jupiter.api.Test;

/** 探活数据契约测试，验证 JSON 恢复及最小字段约束。 */
class ServiceHealthVOTest {

    /**
     * 验证状态载荷可以往返恢复，不引入 Spring 或服务实现依赖。
     *
     * @throws Exception JSON 编解码失败时由测试框架报告。
     */
    @Test
    void roundTripsServiceStatus() throws Exception {
        var mapper = new ObjectMapper();
        var source = new ServiceHealthVO("OUT_OF_SERVICE");
        assertEquals(
                source, mapper.readValue(mapper.writeValueAsBytes(source), ServiceHealthVO.class));
    }

    /** 验证未知状态不被改写为成功，空状态则被字段约束拒绝。 */
    @Test
    void preservesStatusAndRejectsMissingValues() {
        assertEquals("UNKNOWN", new ServiceHealthVO("UNKNOWN").getStatus());
        assertThrows(HubException.class, () -> new ServiceHealthVO(null));
        assertThrows(HubException.class, () -> new ServiceHealthVO(" "));
    }
}
