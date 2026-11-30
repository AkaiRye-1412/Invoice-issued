package com.invoice.grabber.infra.dpapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

/**
 * DPAPI 冒烟测试：验证 JNA 能加载 crypt32 并完成加解密往返。
 *
 * <p>这是"中文安装路径 + jlink + JNA"风险的第一道闸门（02 §5.3 RK5 / M0 验证项）：
 * 若本测试通过而打包后失败，问题基本锁定在 jlink 裁剪掉了 JNA 所需模块或原生库未随包。
 */
class DpapiCryptoTest {

    @Test
    void roundTrip() {
        assumeTrue(DpapiCrypto.supported(), "DPAPI 仅 Windows 可用");

        String plain = "abcd1234-测试中文@qq.com";
        String cipher = DpapiCrypto.encrypt(plain);

        assertNotEquals(plain, cipher, "密文不应等于明文");
        assertEquals(plain, DpapiCrypto.decrypt(cipher), "解密结果应与原文一致");
    }

    @Test
    void decryptBrokenCipherFails() {
        assumeTrue(DpapiCrypto.supported(), "DPAPI 仅 Windows 可用");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> DpapiCrypto.decrypt("bm90LWEtcmVhbC1kcGFwaS1ibG9i"));
        assertEquals(true, ex.getMessage().contains("无法解密"), "应给出可转 3003 的明确错误");
    }

    @Test
    void emptyValueStaysEmpty() {
        assertEquals("", DpapiCrypto.encrypt(""));
        assertEquals("", DpapiCrypto.decrypt(""));
    }
}
