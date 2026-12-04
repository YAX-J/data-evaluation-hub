package com.hub.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.credential.CredentialWriteRequest;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import java.util.HashMap;
import org.junit.jupiter.api.Test;

/** 插件快照不可变及秘密只写序列化契约。 */
class RegistryContractTest {

    /** 元信息深复制，非法标识及空契约被拒绝。 */
    @Test
    void freezesDescriptorAndRejectsInvalidFields() {
        var props = new HashMap<String, Object>();
        props.put("type", "object");
        var descriptor =
                new PluginDescriptor(
                        "operator",
                        "1",
                        "名称",
                        "",
                        PluginKind.OPERATOR,
                        PluginCapability.ROW,
                        props);
        props.put("type", "string");
        assertEquals("object", descriptor.getConfigSchema().get("type"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> descriptor.getConfigSchema().put("x", 1));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new PluginDescriptor(
                                "bad:id",
                                "1",
                                "名称",
                                "",
                                PluginKind.OPERATOR,
                                PluginCapability.ROW,
                                props));
        assertThrows(
                NullPointerException.class,
                () -> new PluginDescriptor("id", "1", "名称", "", null, PluginCapability.ROW, props));
    }

    /**
     * JSON 和字符串表示都不输出秘密，但请求仍可恢复秘密。
     *
     * @throws Exception JSON 编解码失败。
     */
    @Test
    void credentialSecretIsWriteOnly() throws Exception {
        var json = new ObjectMapper();
        var request =
                json.readValue(
                        "{\"name\":\"n\",\"description\":\"\",\"kind\":\"SECRET\",\"secret\":\"test-only-secret\"}",
                        CredentialWriteRequest.class);
        assertEquals("test-only-secret", request.getSecret());
        assertFalse(json.writeValueAsString(request).contains("test-only-secret"));
        assertFalse(request.toString().contains("test-only-secret"));
    }
}
