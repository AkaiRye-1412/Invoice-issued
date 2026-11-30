package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AttachmentIndexTest {

    @Test
    @DisplayName("正文不算附件，PDF 与图片按出现顺序编号")
    void skipsBodyParts() {
        List<MimePart> leaves = List.of(
                new MimePart(null, null, "text/plain", 20),
                new MimePart("attachment", "invoice.pdf", "application/pdf", 4096),
                new MimePart("inline", "logo.jpg", "image/jpeg", 512));

        List<MailAttachment> attachments = AttachmentIndex.index(leaves);

        assertEquals(2, attachments.size());
        assertEquals(1, attachments.get(0).index());
        assertEquals("invoice.pdf", attachments.get(0).fileName());
        assertEquals(2, attachments.get(1).index());
    }

    @Test
    @DisplayName("显式 attachment 但没有文件名也要算，序号仍然占位")
    void attachmentWithoutName() {
        List<MailAttachment> attachments = AttachmentIndex.index(List.of(
                new MimePart("attachment", null, "application/octet-stream", 10),
                new MimePart("attachment", "real.pdf", "application/pdf", 20)));

        assertEquals(2, attachments.size());
        assertEquals("1:", attachments.get(0).attachmentId());
        assertEquals("2:real.pdf", attachments.get(1).attachmentId());
    }

    @Test
    @DisplayName("空白文件名按无名字处理，不算附件")
    void blankName() {
        assertFalse(AttachmentIndex.isAttachment(new MimePart(null, "   ", "text/plain", 1)));
        assertTrue(AttachmentIndex.isAttachment(new MimePart(null, "a.pdf", "application/pdf", 1)));
        assertTrue(AttachmentIndex.isAttachment(new MimePart("ATTACHMENT", null, "application/pdf", 1)),
                "disposition 大小写不敏感");
    }

    @Test
    @DisplayName("空输入不抛异常")
    void empty() {
        assertTrue(AttachmentIndex.index(null).isEmpty());
        assertTrue(AttachmentIndex.index(List.of()).isEmpty());
        assertFalse(AttachmentIndex.isAttachment(null));
    }
}
