package com.invoice.grabber.infra.mail;

import java.io.InputStream;

/**
 * 按"邮件 UID + 附件序号"取回附件字节（M4 对外的唯一入口）。
 *
 * <p>只依赖这个接口的收益：M4/M5 的单测可以塞入内存实现，不必连 QQ；
 * 而真实实现（{@link JakartaAttachmentFetcher}）负责把 IMAP 分段读取、base64 解码、
 * 异常归类全部收在一处。
 *
 * <p><b>返回的是已解码的字节流</b>：邮件里 PDF 附件通常是 {@code Content-Transfer-Encoding:
 * base64}，直接读 {@code Part.getInputStream()} 拿到的是 base64 文本而不是 PDF 本体。
 *
 * <p>调用方负责关闭流；流读不完时的 {@code IOException} 也要由调用方判定是"单条失败"还是"连接失效"。
 */
public interface AttachmentFetcher {

    /**
     * @param mailUid         IMAP UID
     * @param attachmentIndex 附件序号，从 1 开始（与 {@code attachment_id} 的序号同源）
     * @return 附件的解码后字节流
     * @throws AttachmentFetchException 定位失败或取件失败；{@code kind()} 决定是否中止本轮
     */
    InputStream open(long mailUid, int attachmentIndex) throws AttachmentFetchException;
}
