package com.invoice.grabber.infra.mail;

import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;

/** {@link MailConnection} 的 Jakarta Mail 实现：只负责关得干净、判得出来。 */
public final class JakartaMailConnection implements MailConnection {

    private final Store store;
    private final Folder inbox;

    public JakartaMailConnection(Store store, Folder inbox) {
        this.store = store;
        this.inbox = inbox;
    }

    @Override
    public Store store() {
        return store;
    }

    @Override
    public Folder inbox() {
        return inbox;
    }

    @Override
    public boolean isOpen() {
        try {
            return store.isConnected() && inbox.isOpen();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** 关连接不抛异常：收尾路径上再抛一个异常只会掩盖真正的失败原因。 */
    @Override
    public void close() {
        if (inbox != null && inbox.isOpen()) {
            try {
                // false = 不 expunge，绝不改动服务端邮件（R18）
                inbox.close(false);
            } catch (MessagingException | RuntimeException ignored) {
                // 连接已经断了，关不掉属正常
            }
        }
        if (store != null && store.isConnected()) {
            try {
                store.close();
            } catch (MessagingException | RuntimeException ignored) {
                // 同上
            }
        }
    }
}
