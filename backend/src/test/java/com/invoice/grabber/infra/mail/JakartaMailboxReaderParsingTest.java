package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZonedDateTime;
import java.util.List;

import org.eclipse.angus.mail.imap.protocol.FetchResponse;
import org.eclipse.angus.mail.imap.protocol.IMAPResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 验证"一条 FETCH 响应 → 一封 {@link MailMessage}"的解析口径。
 *
 * <p>这些用例用 IMAP 响应**原文**喂给 JavaMail 自己的解析器，因此覆盖的不只是我们的
 * 映射代码，也包括"响应里到底有没有我们以为的字段"——正是 M3 最容易出错的地方：
 * 序号从几开始、非 PDF 是否占位、RFC 2231 文件名是否已解码、时间取的是不是 INTERNALDATE。
 */
class JakartaMailboxReaderParsingTest {

    private static FetchResponse fetch(String response) throws Exception {
        return new FetchResponse(new IMAPResponse(response));
    }

    /** 2026-11-30 09:15:00 +0800 */
    private static final long RECEIVED = ZonedDateTime.of(2026, 11, 30, 9, 15, 0, 0,
            java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();

    @Test
    @DisplayName("普通 multipart：正文不算附件，PDF 与图片各占一个序号")
    void mixedAttachments() throws Exception {
        MailMessage message = JakartaMailboxReader.toMessage(fetch(
                "* 1 FETCH (UID 100 INTERNALDATE \"30-Nov-2026 09:15:00 +0800\" "
                + "ENVELOPE (\"Mon, 30 Nov 2026 09:14:00 +0800\" \"=?UTF-8?B?5Y+R56Wo?=\" "
                + "((\"Invoice\" NIL \"billing\" \"meituan.com\")) NIL NIL ((\"me\" NIL \"user\" \"qq.com\")) "
                + "NIL NIL NIL \"<id@x>\") "
                + "BODYSTRUCTURE ((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 20 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"invoice.pdf\") NIL NIL \"BASE64\" 4096 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME\" \"invoice.pdf\")) NIL NIL)"
                + "(\"IMAGE\" \"JPEG\" (\"NAME\" \"logo.jpg\") NIL NIL \"BASE64\" 512 NIL "
                + "(\"INLINE\" (\"FILENAME\" \"logo.jpg\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b1\") NIL NIL NIL))"));

        assertEquals(100L, message.uid());
        assertEquals(RECEIVED, message.receivedAt(), "必须取 INTERNALDATE，而不是 Date 头 09:14");
        assertEquals(List.of("billing@meituan.com"), message.from());
        assertEquals("发票", message.subject(), "RFC 2047 主题应解码");

        assertEquals(2, message.attachments().size(), "正文 text/plain 不算附件");
        MailAttachment pdf = message.attachments().get(0);
        assertEquals(1, pdf.index());
        assertEquals("invoice.pdf", pdf.fileName());
        assertEquals("application/pdf", pdf.contentType());
        assertEquals(4096, pdf.size());
        assertEquals("1:invoice.pdf", pdf.attachmentId());

        MailAttachment image = message.attachments().get(1);
        assertEquals(2, image.index());
        assertEquals("logo.jpg", image.fileName());
    }

    @Test
    @DisplayName("RFC 2231 文件名要解码，否则去重键会随编码形式变化")
    void rfc2231FileName() throws Exception {
        MailMessage message = JakartaMailboxReader.toMessage(fetch(
                "* 2 FETCH (UID 101 INTERNALDATE \"01-Nov-2026 00:00:00 +0800\" "
                + "ENVELOPE (NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL) "
                + "BODYSTRUCTURE ((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME*\" \"UTF-8''%E5%8F%91%E7%A5%A8.pdf\") NIL NIL \"BASE64\" 10 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME*\" \"UTF-8''%E5%8F%91%E7%A5%A8.pdf\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b1\") NIL NIL NIL))"));

        assertEquals(1, message.attachments().size());
        assertEquals("发票.pdf", message.attachments().get(0).fileName());
        assertEquals("1:发票.pdf", message.attachments().get(0).attachmentId());
    }

    @Test
    @DisplayName("嵌套 multipart：按深度优先顺序编号，非 PDF 占位")
    void nestedMultipartKeepsOrder() throws Exception {
        MailMessage message = JakartaMailboxReader.toMessage(fetch(
                "* 3 FETCH (UID 102 INTERNALDATE \"02-Nov-2026 12:00:00 +0800\" "
                + "ENVELOPE (NIL \"对账单\" NIL NIL NIL NIL NIL NIL NIL NIL) "
                + "BODYSTRUCTURE (((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL NIL)"
                + "(\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 9 1 NIL NIL NIL NIL)"
                + " \"ALTERNATIVE\" (\"BOUNDARY\" \"b0\") NIL NIL NIL)"
                + "(\"APPLICATION\" \"ZIP\" (\"NAME\" \"pics.zip\") NIL NIL \"BASE64\" 99 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME\" \"pics.zip\")) NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"statement.pdf\") NIL NIL \"BASE64\" 88 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME\" \"statement.pdf\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b1\") NIL NIL NIL))"));

        List<MailAttachment> attachments = message.attachments();
        assertEquals(2, attachments.size());
        assertEquals("1:pics.zip", attachments.get(0).attachmentId(), "先出现的 ZIP 占 1 号");
        assertEquals("2:statement.pdf", attachments.get(1).attachmentId(), "PDF 序号不能是 1");
    }

    @Test
    @DisplayName("没有 BODYSTRUCTURE 时按无附件处理，不抛异常")
    void missingBodyStructure() throws Exception {
        MailMessage message = JakartaMailboxReader.toMessage(fetch(
                "* 4 FETCH (UID 103 INTERNALDATE \"03-Nov-2026 08:00:00 +0800\" "
                + "ENVELOPE (NIL \"无附件\" NIL NIL NIL NIL NIL NIL NIL NIL))"));

        assertEquals(103L, message.uid());
        assertTrue(message.attachments().isEmpty());
        assertEquals("无附件", message.subject());
    }

    @Test
    @DisplayName("无主题、无发件人时给 null / 空列表，不塞占位串")
    void nullFields() throws Exception {
        MailMessage message = JakartaMailboxReader.toMessage(fetch(
                "* 5 FETCH (UID 104 INTERNALDATE \"04-Nov-2026 08:00:00 +0800\" "
                + "ENVELOPE (NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL))"));

        assertNull(message.subject());
        assertTrue(message.from().isEmpty());
        assertNotNull(message.attachments());
    }
}
