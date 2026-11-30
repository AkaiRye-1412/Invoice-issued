package com.invoice.grabber.service.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;
import com.invoice.grabber.entity.ConfigEntity;
import com.invoice.grabber.infra.dpapi.DpapiCrypto;
import com.invoice.grabber.infra.mail.MailCredentials;
import com.invoice.grabber.mapper.ConfigMapper;

/** 取凭据：2003 与 3003 的分界（04 §3.5 业务规则 2）。 */
class ConfigServiceCredentialsTest {

    private final ConfigMapper mapper = mock(ConfigMapper.class);
    private final ConfigService service = new ConfigService(mapper, new ObjectMapper());

    private void given(String mail, String cipher) {
        ConfigEntity entity = new ConfigEntity();
        entity.setId(1);
        entity.setMailAccount(mail);
        entity.setAuthCode(cipher);
        when(mapper.selectById(1)).thenReturn(entity);
    }

    @Test
    @DisplayName("没存过授权码 → 2003（配置不完整），不是 3003")
    void missingAuthCodeIsIncomplete() {
        given("88888888@qq.com", "");
        BizException ex = assertThrows(BizException.class, service::requireCredentials);
        assertEquals(ErrorCode.CONFIG_INCOMPLETE, ex.getCode());
    }

    @Test
    @DisplayName("没存过邮箱 → 2003")
    void missingMailIsIncomplete() {
        given("", "some-cipher");
        BizException ex = assertThrows(BizException.class, service::requireCredentials);
        assertEquals(ErrorCode.CONFIG_INCOMPLETE, ex.getCode());
    }

    @Test
    @DisplayName("密文损坏（换机/拷库）→ 3003，不能报成 3001")
    void brokenCipherIsUndecryptable() {
        given("88888888@qq.com", "not-a-dpapi-blob");
        BizException ex = assertThrows(BizException.class, service::requireCredentials);
        assertEquals(ErrorCode.AUTH_UNDECRYPTABLE, ex.getCode());
    }

    @Test
    @DisplayName("密文可解 → 返回邮箱与明文授权码")
    void decryptsToPlainCredential() {
        Assumptions.assumeTrue(DpapiCrypto.supported(), "DPAPI 仅在 Windows 上可用");
        String cipher = DpapiCrypto.encrypt("abcd1234");
        given("88888888@qq.com", cipher);

        MailCredentials credentials = service.requireCredentials();
        assertEquals("88888888@qq.com", credentials.account());
        assertEquals("abcd1234", credentials.authCode());
    }
}
