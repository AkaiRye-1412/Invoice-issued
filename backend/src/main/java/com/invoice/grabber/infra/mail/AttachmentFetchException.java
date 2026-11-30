package com.invoice.grabber.infra.mail;

/**
 * 取单个附件失败。{@link Kind} 决定上层怎么办——这是"该继续的继续、该停的停"的判据（01 §二 M4）。
 *
 * <p>混用两种失败会直接违背需求：把连接失效当单条失败，会对着一条死连接逐个重试到超时；
 * 把单条失败当连接失效，会让"某个附件坏了"变成"整轮中止"。
 */
public final class AttachmentFetchException extends Exception {

    public enum Kind {
        /** 邮件或附件已不在服务端（被删/被移走/结构变化）。记单条失败，继续下一个。 */
        GONE,
        /** 连接已失效（FolderClosed / StoreClosed / 底层连接异常）。中止本轮，报 {@code 3002}。 */
        CONNECTION_LOST,
        /** 单次取件失败（socket 读超时、服务端报错）。记单条失败，继续下一个（R16）。 */
        FAILED
    }

    private final Kind kind;

    public AttachmentFetchException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public AttachmentFetchException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
