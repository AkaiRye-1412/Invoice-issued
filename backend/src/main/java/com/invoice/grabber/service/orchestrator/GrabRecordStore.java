package com.invoice.grabber.service.orchestrator;

import java.util.Set;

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
     * 取"这个保存目录的收件箱里已经抓过的附件"集合。
     *
     * <p>{@code saveDir} 必须参与查询（03 §3.2 第 9 点）：去重按保存目录隔离，
     * 漏掉它会把旧目录的记录当成本目录已抓过，直接导致换目录后再也不下载。
     *
     * @return 可直接用 {@link #keyOf(long, String)} 判存在性的集合
     */
    Set<String> grabbedKeys(String saveDir, String folder);

    /** 落盘成功后写一条记录。同一附件重复写会撞唯一索引（这是有意的兜底）。 */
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
