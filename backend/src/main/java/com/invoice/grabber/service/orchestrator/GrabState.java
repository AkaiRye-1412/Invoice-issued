package com.invoice.grabber.service.orchestrator;

/** 抓取状态机（架构 2.3 / 04 §四）。 */
public enum GrabState {

    IDLE("就绪", true, false),
    PRECHECK("检查保存目录…", false, true),
    CONNECTING("连接邮箱（IMAP）…", false, true),
    SCANNING("正在扫描收件箱并筛选邮件…", false, true),
    DOWNLOADING("下载附件…", false, true),
    FINISHING("正在收尾…", false, false);

    private final String text;
    private final boolean canStart;
    private final boolean canStop;

    GrabState(String text, boolean canStart, boolean canStop) {
        this.text = text;
        this.canStart = canStart;
        this.canStop = canStop;
    }

    public String getText() {
        return text;
    }

    public boolean isCanStart() {
        return canStart;
    }

    public boolean isCanStop() {
        return canStop;
    }
}
