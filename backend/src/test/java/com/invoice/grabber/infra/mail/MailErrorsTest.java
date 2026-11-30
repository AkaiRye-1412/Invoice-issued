package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ConnectException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;

/** 错误码归口：3001 只给"凭据不对"，3002 给"连不上"（评审 E3 / api-rules §4）。 */
class MailErrorsTest {

    @Test
    @DisplayName("AuthenticationFailedException → 3001")
    void authExceptionMapsTo3001() {
        BizException ex = MailErrors.translate(new AuthenticationFailedException("Login fail"), true);
        assertEquals(ErrorCode.AUTH_INVALID, ex.getCode());
    }

    @Test
    @DisplayName("普通 MessagingException 里的 login fail 文本也归 3001（QQ 把认证失败包在通用异常里）")
    void nestedLoginFailMapsTo3001() {
        MessagingException wrapper = new MessagingException("Folder open failed",
                new MessagingException("LOGIN fail. Please enter your authorization code"));
        assertEquals(ErrorCode.AUTH_INVALID, MailErrors.translate(wrapper, true).getCode());
    }

    @Test
    @DisplayName("连接被拒 → 3002")
    void connectFailureMapsTo3002() {
        MessagingException ex = new MessagingException("connect failed", new ConnectException("Connection refused"));
        assertEquals(ErrorCode.MAIL_UNREACHABLE, MailErrors.translate(ex, true).getCode());
    }

    @Test
    @DisplayName("非登录阶段的认证异常不冒充 3001（只有在登录时才可能是凭据问题）")
    void authExceptionOutsideLoginIsNot3001() {
        BizException ex = MailErrors.translate(new AuthenticationFailedException("Login fail"), false);
        assertEquals(ErrorCode.MAIL_UNREACHABLE, ex.getCode());
    }

    @Test
    @DisplayName("三类错误的文案互不相同，用户能据此判断下一步动作")
    void messagesAreDistinct() {
        String auth = MailErrors.authInvalid().getMessage();
        String net = MailErrors.unreachable(new ConnectException()).getMessage();
        String cipher = MailErrors.undecryptable(new IllegalStateException("坏密文")).getMessage();

        assertEquals("授权码无效或已失效，请重新生成并填写", auth);
        assertEquals("无法连接邮箱服务器，请检查网络后重试", net);
        assertEquals("授权码无法解密，请重新填写", cipher);
        assertTrue(!auth.equals(net) && !net.equals(cipher) && !auth.equals(cipher));
    }

    @Test
    @DisplayName("凭据对象不会被日志打印出明文授权码")
    void credentialsToStringMasksSecret() {
        String text = new MailCredentials("a@b.com", "secret-code").toString();
        assertTrue(text.contains("a@b.com"));
        assertTrue(!text.contains("secret-code"));
    }
}
