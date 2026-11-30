package com.invoice.grabber.infra.mail;

import java.util.ArrayList;
import java.util.List;

/**
 * 附件识别与编号规则（03 §3.2 的 {@code attachment_id} 口径）。
 *
 * <p><b>为什么单独抽出来</b>：序号是去重键的一部分，一旦两次扫描给出不同的序号，
 * 同一封邮件同一附件会被当成新文件重复下载。所以"什么算附件""序号怎么数"必须只有一份实现，
 * 扫描（BODYSTRUCTURE）与下载（Part 树）都走这里。
 *
 * <p>规则：
 * <ol>
 *   <li>只看**叶子**节点，深度优先、按邮件里的自然顺序（multipart 递归展开）；</li>
 *   <li>{@code message/rfc822} 视为**一个**附件，不展开它内部的部件——转发邮件里的附件
 *       属于被转发的那封，不属于这封；</li>
 *   <li>算附件的条件：有文件名（filename/name 参数），或 disposition 显式为
 *       {@code attachment}。正文 text 部分没有文件名，天然被排除；</li>
 *   <li>序号从 1 开始、**非 PDF 附件也占位**，避免新增非 PDF 附件导致后续序号整体错位。</li>
 * </ol>
 */
public final class AttachmentIndex {

    private AttachmentIndex() {
    }

    /**
     * 给已按自然顺序展开的叶子节点编号。
     *
     * @param leaves 深度优先展开后的叶子，顺序即邮件里的出现顺序
     * @return 仅附件，序号从 1 连续
     */
    public static List<MailAttachment> index(List<MimePart> leaves) {
        if (leaves == null || leaves.isEmpty()) {
            return List.of();
        }
        List<MailAttachment> out = new ArrayList<>();
        int index = 0;
        for (MimePart part : leaves) {
            if (!isAttachment(part)) {
                continue;
            }
            index++;
            out.add(new MailAttachment(index, part.fileName(), part.contentType(), part.size()));
        }
        return List.copyOf(out);
    }

    /** 是否算作附件（见类注释第 3 条）。 */
    public static boolean isAttachment(MimePart part) {
        if (part == null) {
            return false;
        }
        String name = part.fileName();
        if (name != null && !name.isBlank()) {
            return true;
        }
        return "attachment".equalsIgnoreCase(part.disposition());
    }
}
