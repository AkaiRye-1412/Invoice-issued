package com.invoice.grabber.infra.mail;

import jakarta.mail.Folder;
import jakarta.mail.Store;

/**
 * 一次已建立的 IMAP 连接。
 *
 * <p>存在的意义是把 Jakarta Mail 收在一个可替换的边界内：M3/M4 只依赖这个接口，
 * 单测可以塞入 mock 邮箱，不必真的连 QQ。
 *
 * <p>不提供重连（R20：连接失效即中止本轮，不自动重连）。
 */
public interface MailConnection extends AutoCloseable {

    /** IMAP Store，M3 需要用它做 UID 搜索。 */
    Store store();

    /** 已以 {@code READ_ONLY} 打开的收件箱（R18：不修改邮件）。 */
    Folder inbox();

    /** 连接是否仍可用；扫描/下载阶段每次取用前应判断一次。 */
    boolean isOpen();

    /** 关闭连接，不抛异常（收尾路径不能因为关连接失败而掩盖真实原因）。 */
    @Override
    void close();
}
