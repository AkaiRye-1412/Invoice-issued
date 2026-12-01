-- =============================================================
-- 发票 PDF 抓取工具 · 数据库建表脚本（SQLite）
-- 版本：v1  日期：2026-11-30
-- 依据：doc/design/03.数据库设计.md、doc/rules/database-rules.md
-- 说明：程序启动时幂等执行；不使用物理外键（DB-02）
-- =============================================================

PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = OFF;

-- -------------------------------------------------------------
-- 表 1：config（单行配置表）
-- 单账号、单套配置（R5 / R14），永远只有 id = 1 的一行
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS config (
    id            INTEGER PRIMARY KEY,                     -- 固定为 1（由 Service 保证；不加 CHECK，见 03 §3.1 约束）
    mail_account  TEXT    NOT NULL,                        -- 邮箱地址（明文）
    auth_code     TEXT    NOT NULL DEFAULT '',             -- 授权码（DPAPI 加密后的密文，DB-40）
    senders       TEXT    NOT NULL DEFAULT '[]',           -- 发件人白名单，JSON 数组
    keywords      TEXT    NOT NULL DEFAULT '[]',           -- 主题关键词，JSON 数组
    date_from     INTEGER,                                  -- 闭区间左端：起始日 00:00:00.000（本机时区），空=不限
    date_to       INTEGER,                                  -- 闭区间右端：结束日 23:59:59.999（本机时区），空=不限
    save_dir      TEXT    NOT NULL DEFAULT '',             -- 保存根目录
    created_at    INTEGER NOT NULL,                         -- 毫秒时间戳
    updated_at    INTEGER NOT NULL                          -- 毫秒时间戳
);

-- -------------------------------------------------------------
-- 表 2：grab_record（抓取记录，用于按附件去重）
-- 去重键：(save_dir, folder, mail_uid, attachment_id)，见 Q2 确认 + 二轮确认（去重按保存目录隔离）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS grab_record (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    save_dir       TEXT    NOT NULL,                        -- 保存根目录绝对路径（= 落盘时的 config.save_dir）
    folder         TEXT    NOT NULL,                        -- 邮件所在文件夹，如 INBOX
    mail_uid       INTEGER NOT NULL,                        -- IMAP UID（文件夹内唯一）
    attachment_id  TEXT    NOT NULL,                        -- "附件序号:原文件名"
    file_name      TEXT    NOT NULL,                        -- 实际落盘文件名（含重名序号）
    file_path      TEXT    NOT NULL,                        -- 相对保存根目录的路径，现在是文件名，如 发票.pdf
    file_size      INTEGER NOT NULL DEFAULT 0,              -- 字节数
    saved_at       INTEGER NOT NULL,                        -- 落盘时间（毫秒）
    invoice_no     TEXT,                                    -- 发票号码：跨邮件去重键（v2，可空）
    created_at     INTEGER NOT NULL,
    updated_at     INTEGER NOT NULL
);

-- 注意：invoice_no 的索引不在这里建。老库的 grab_record 没有这一列，
-- schema.sql 先于列迁移执行，直接建索引会报 "no such column"。
-- 索引统一在 DataSourceConfig.migrateInvoiceNo() 里（先补列，再建索引）。

-- -------------------------------------------------------------
-- 唯一索引：防止同一附件重复入库（R10 去重 / R25 按附件去重）
-- 注意：含 save_dir——换保存目录后视为"未抓过"，会在新目录重新落一份
-- -------------------------------------------------------------
CREATE UNIQUE INDEX IF NOT EXISTS uk_grab_mail_attach
    ON grab_record (save_dir, folder, mail_uid, attachment_id);

-- 普通索引：按落盘时间查询
CREATE INDEX IF NOT EXISTS idx_grab_saved_at
    ON grab_record (saved_at);

-- -------------------------------------------------------------
-- 初始配置行（若不存在则插入，幂等）
-- 说明：应用层在首次启动时也会兜底创建，这里保证 schema 后即可用
-- -------------------------------------------------------------
INSERT INTO config (id, mail_account, auth_code, senders, keywords,
                    date_from, date_to, save_dir, created_at, updated_at)
SELECT 1, '', '', '[]', '[]', NULL, NULL, '',
       CAST(strftime('%s','now') AS INTEGER) * 1000,
       CAST(strftime('%s','now') AS INTEGER) * 1000
WHERE NOT EXISTS (SELECT 1 FROM config WHERE id = 1);
