package com.invoice.grabber.service.orchestrator;

import java.util.Map;

/**
 * 抓取记录（去重依据）的读写口子（M6 专用，02 §3.1 DB-31）。
 *
 * <p>为什么是接口：M6 的编排逻辑要能在内存里跑单测，不能每条用例都起一个 SQLite 库；
 * 真实实现见 {@link MybatisGrabRecordStore}。
 *
 * <p><b>纪律</b>：查询只在每轮"扫描完成 → 开始下载"之间发生一次（批量），
 * 绝不在循环里逐条查库；M3/M4 不认识这个接口，它们只看编排层传进来的清单。
 */
public interface GrabRecordStore {

    /**
     * 取"这个保存目录的收件箱里已经抓过的附件"：去重键 → 相对文件路径。
     *
     * <p>为什么返回值要带路径而不是光给键：记录只说明"曾经抓过"，文件可能已被用户删掉。
     * 只有**文件仍在该路径上**才算真的抓过，否则用户清空目录后永远显示"全部跳过"、
     * 目录里却一个文件都没有（2026-11-30 用户提出）。
     *
     * <p>{@code saveDir} 必须参与查询（03 §3.2 第 9 点）：去重按保存目录隔离，
     * 漏掉它会把旧目录的记录当成本目录已抓过，直接导致换目录后再也不下载。
     *
     * @return 键可用 {@link #keyOf(long, String)} 生成；值为相对 {@code saveDir} 的路径
     */
    Map<String, String> grabbedFiles(String saveDir, String folder);

    /**
     * 取"这个保存目录已抓过的发票号码"（2026-12-01 用户新规则：不同邮件同一号码只留一份）。
     *
     * <p>与 {@link #grabbedFiles} 分开一个方法，是为了让编排层能只在需要时多查一次；
     * 号码为空的旧记录不计入。
     *
     * @return 发票号码 → 相对文件路径；文件已被用户删掉的号码也返回（由调用方结合磁盘判断）
     */
    Map<String, String> grabbedInvoiceNos(String saveDir, String folder);

    /**
     * 写一条记录；同一附件已存在则**覆盖**。
     *
     * <p>需要覆盖是因为"文件被删后重新抓"：同一 {@code (save_dir, folder, uid, attachment_id)}
     * 会第二次写入，直接 insert 会撞唯一索引，让本来已经成功的下载被记成失败。
     */
    void save(GrabRecord record);

    /**
     * 去重键：{@code UID + \0 + attachmentId}。
     *
     * <p>不用冒号连接：{@code attachmentId} 自身就是 {@code "序号:原名"}，
     * 再叠一个冒号后无法可靠切分；{@code \0} 不可能出现在文件名里。
     */
    static String keyOf(long mailUid, String attachmentId) {
        return mailUid + "\u0000" + attachmentId;
    }
}
