package com.invoice.grabber.infra.mail;

/**
 * 一次登录所需的凭据（邮箱 + **已解密的**授权码）。
 *
 * <p>只在内存中流转：授权码明文不落库、不入日志、不进接口响应（API-05）。
 * 生命周期与本轮任务一致（配置快照，Q2）。
 */
public record MailCredentials(String account, String authCode) {

    @Override
    public String toString() {
        // 防止某人把整个对象打进日志
        return "MailCredentials[account=" + account + ", authCode=***]";
    }
}
