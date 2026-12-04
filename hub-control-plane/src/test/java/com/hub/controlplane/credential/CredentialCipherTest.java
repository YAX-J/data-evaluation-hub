package com.hub.controlplane.credential;
import com.hub.controlplane.config.VaultProperties;
import com.hub.controlplane.service.credential.CredentialCipher;
import com.hub.core.exception.HubException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** 验证真实 JCA 随机 IV、认证绑定及轮换，不模拟密码算法。 */
class CredentialCipherTest {
    /**
     * 建立测试专用部署密钥，绝不是业务秘密。
     * @return 独立配置。
     */
    private VaultProperties properties() {
        var p=new VaultProperties();p.setEnabled(true);p.setActiveKeyId("old");
        p.setKeys(new HashMap<>(Map.of("old",Base64.getEncoder().encodeToString(new byte[32]),
            "new",Base64.getEncoder().encodeToString("12345678901234567890123456789012".getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
        return p;
    }
    /** 相同秘密每次密文不同，跨项目、跨引用和篡改必须认证失败。 */
    @Test void authenticatesScopeAndRejectsTampering(){
        var cipher=new CredentialCipher(properties());
        var a=cipher.encrypt("p","r","test-only-secret");
        var b=cipher.encrypt("p","r","test-only-secret");
        assertFalse(Arrays.equals(a.getIv(),b.getIv()));assertFalse(Arrays.equals(a.getCiphertext(),b.getCiphertext()));
        cipher.authenticate("p","r",a);
        assertThrows(HubException.class,()->cipher.authenticate("other","r",a));
        assertThrows(HubException.class,()->cipher.authenticate("p","other",a));
        a.getCiphertext()[0]^=1;
        var error=assertThrows(HubException.class,()->cipher.rewrap("p","r",a));
        assertFalse(error.toString().contains("test-only-secret"));
    }
    /** 切换活动密钥后重包，移除旧密钥后新密文仍可认证。 */
    @Test void rotatesWithoutChangingReference(){
        var p=properties();var cipher=new CredentialCipher(p);
        var old=cipher.encrypt("p","ref","测试秘密");
        p.setActiveKeyId("new");var fresh=cipher.rewrap("p","ref",old);
        assertEquals("new",fresh.getKeyId());assertFalse(Arrays.equals(old.getIv(),fresh.getIv()));
        p.getKeys().remove("old");cipher.authenticate("p","ref",fresh);
        assertThrows(HubException.class,()->cipher.rewrap("p","ref",old));
        p.setActiveKeyId("missing");
        assertTrue(cipher.status().isEnabled());assertFalse(cipher.status().isAvailable());
    }
    /** 默认关闭，错误主密钥和不存在的活动密钥不能降级。 */
    @Test void failsClosedForInvalidConfiguration(){
        var disabled=new CredentialCipher(new VaultProperties());
        assertFalse(disabled.status().isAvailable());assertThrows(HubException.class,()->disabled.encrypt("p","r","x"));
        var p=properties();p.setActiveKeyId("missing");assertThrows(HubException.class,()->new CredentialCipher(p));
        p.setActiveKeyId("old");p.getKeys().put("old","invalid-base64");
        assertThrows(HubException.class,()->new CredentialCipher(p));
        p.getKeys().put("old",Base64.getEncoder().encodeToString(new byte[16]));
        assertThrows(HubException.class,()->new CredentialCipher(p));
    }
}
