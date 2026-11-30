package com.invoice.grabber.infra.mail;

/**
 * 建立 IMAP 连接（M2）。
 *
 * <p>只有一个方法：把"凭据"换成"已打开收件箱的连接"。失败必须抛
 * {@code 3001 / 3002}（见 {@link MailErrors}），由调用方决定是同步返回还是走 SSE 中止。
 *
 * <p>之所以抽成接口：M3 的筛选逻辑要能用 mock 邮箱跑单测，不能每次真的连 QQ。
 */
public interface MailConnector {

    /**
     * 连接并登录，打开收件箱（只读）。
     *
     * @throws com.invoice.grabber.common.BizException {@code 3001} 授权码无效、{@code 3002} 连不上/超时
     */
    MailConnection connect(MailCredentials credentials);
}
