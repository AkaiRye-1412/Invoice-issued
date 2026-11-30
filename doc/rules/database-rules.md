# 数据库设计规范（database-rules）

> 适用范围：`发票抓取` 项目。基于 `CLAUDE.md` 第 3、5 节既有要求拟定，2026-11-30 经用户确认后生效。
> 技术栈：SQLite（单文件，`data/app.db`）+ MyBatis-Plus + MyBatis-Plus Generator/手写 Mapper。
> 冲突处理：本规范与 `CLAUDE.md` 冲突时，以 `CLAUDE.md` 为准；本规范与后续设计文档冲突时，**先问用户，不得自行改规范**。

---

## 一、总体原则

| # | 规则 | 说明 |
| --- | --- | --- |
| DB-01 | **一个数据库文件承载全部应用数据** | 本项目只有 `data/app.db`；不引入 MySQL/Redis 等外部存储（架构 A-1 已定） |
| DB-02 | **禁止创建物理外键** | 见第三节，沿用 `CLAUDE.md` 既有规范 |
| DB-03 | **表名、字段名小写下划线（snake_case）** | 如 `grab_record`、`attachment_id` |
| DB-04 | **Java 实体使用驼峰 + MyBatis-Plus 自动映射** | 实体类 `@TableName("grab_record")`，字段 `@TableField("attachment_id")` 或开启 `map-underscore-to-camel-case` |
| DB-05 | **所有表必须包含审计字段** | `created_at`、`updated_at`（见第四节） |
| DB-06 | **设计文档与建表脚本必须一致** | `doc/design/03.数据库设计.md` 与 `scripts/sql/schema.sql` 逐字段对齐，评审阶段会校验 |
| DB-07 | **不得擅自新增表或字段** | 新增属于需求/设计变更，须先确认 |

---

## 二、命名规范

| 对象 | 规范 | 示例 |
| --- | --- | --- |
| 表名 | 小写、下划线分隔、单数或复数统一 | `config`（单行配置表）、`grab_record`（抓取记录） |
| 字段名 | 小写下划线 | `mail_uid`、`file_path`、`saved_at` |
| 主键 | 统一 `id` | `id INTEGER PRIMARY KEY AUTOINCREMENT` |
| 唯一索引 | `uk_<表名简写>_<字段>` | `uk_grab_mail_attach` |
| 普通索引 | `idx_<表名简写>_<字段>` | `idx_grab_saved_at` |
| 布尔字段 | 用 `INTEGER` 存 0/1，字段名不加 `is_` 前缀 | `enabled`、`deleted` |
| 时间字段 | `INTEGER` 存毫秒时间戳（SQLite 推荐），字段名统一后缀 | `created_at`、`updated_at`、`saved_at` |
| 金额/大小 | `INTEGER` 存字节数 / 分（避免浮点误差） | `file_size` |

> 时间存储说明：SQLite 没有原生 `DATETIME`，**统一用 `INTEGER` 存 Unix 毫秒**，便于跨版本与直接用 `Date` 映射；不使用 TEXT 日期字符串（排序/索引效率与格式一致性都更好）。

---

## 三、外键策略（重要）

**本项目禁止创建物理外键（`FOREIGN KEY` 约束）。**

理由与做法：

1. **规范沿用**：`CLAUDE.md` 明确要求禁止物理外键，本项目保持一致。
2. **逻辑关联**：表之间的关联关系写清楚在 `doc/design/03.数据库设计.md` 的“逻辑关联”一节，但**数据库层不建约束**。
3. **一致性由应用层保证**：级联删除、引用完整性由 Service 层逻辑处理。
4. **本项目实际影响很小**：`config`（1 行，无引用）与 `grab_record`（独立记录，不引用任何表）本就**没有外键关系**，不会因为这条规范产生额外负担。
5. **索引仍要建**：外键虽不建约束，但**关联查询字段必须有索引**（如按时间查记录、按附件标识查重），索引与唯一约束照常创建。

---

## 四、审计字段与数据生命周期

每张表必须包含：

| 字段 | 类型 | 规则 |
| --- | --- | --- |
| `created_at` | INTEGER（毫秒） | 插入时由应用层赋值，不可空 |
| `updated_at` | INTEGER（毫秒） | 插入与每次更新时由应用层赋值 |

> 不使用数据库触发器自动维护时间戳，**由应用层写入**，避免 SQLite 触发器在不同版本下的行为差异，也便于单元测试。

**删除策略**：

- `config`：只有 1 行，**不删除**，只更新（单账号、单套配置，见 R5/R14）。
- `grab_record`：作为去重依据，**正常情况不删除**（R10 / R25 依赖它判断"已抓过"）。若未来提供“重置去重记录”能力（需求未定义），需先确认。
- 删除一律**禁用物理删除**，如确需软删除则用 `deleted` 标记；本项目当前无删除场景。

---

## 五、建表与变更管理（已确认：schema.sql + 启动自校验）

| # | 规则 |
| --- | --- |
| DB-10 | 建表脚本统一放在 `scripts/sql/schema.sql`，使用 `CREATE TABLE IF NOT EXISTS` |
| DB-11 | 程序启动时**自动执行**该脚本（幂等），建表失败则不启动并明确报错 |
| DB-12 | 表结构变更：先改 `schema.sql`，再在 03 文档同步，最后更新迁移语句 |
| DB-13 | 引入 Flyway 属事后升级方案；当前不引入，保持简单 |
| DB-14 | 开发期允许重建 `app.db`；**生产/有数据后不允许直接删除库作为“迁移手段”** |

**schema.sql 结构约定**：

```sql
-- 版本标记，便于排查
-- version: 1  updated: 2026-11-30

CREATE TABLE IF NOT EXISTS config ( ... );
CREATE TABLE IF NOT EXISTS grab_record ( ... );

CREATE UNIQUE INDEX IF NOT EXISTS uk_grab_mail_attach ON grab_record (save_dir, folder, mail_uid, attachment_id);
CREATE INDEX IF NOT EXISTS idx_grab_saved_at ON grab_record (saved_at);
```

> 具体字段在第三阶段（`03.数据库设计.md`）定义，本规范只约定形式与纪律。
>
> 修订（2026-11-30，评审项 D2-①）：示例唯一索引原写为 `(mail_uid, attachment_id)` 两列，缺少 `folder`。去重键必须含文件夹——同一 UID 在不同文件夹下是不同的邮件，且 IMAP 重建索引后 UID 会重排，缺列会导致跨文件夹误判"已抓过"。
>
> 再修订（2026-11-30 二轮，评审项 E2）：去重范围**按保存目录隔离**，唯一索引增列 `save_dir`，共**四列**。漏掉它会退化成"换保存目录后全部判已抓过、新目录没有文件"。**与 `03.数据库设计.md` / `scripts/sql/schema.sql` 的四列定义保持一致。**

---

## 六、索引规范

| # | 规则 |
| --- | --- |
| DB-20 | 唯一性由业务决定的组合，建**唯一索引**（如"保存目录+文件夹+邮件+附件标识"防重复，对应 R25 按附件去重） |
| DB-21 | 高频查询字段必须建索引，禁止依赖全表扫描（个人数据量虽小，仍是基本纪律） |
| DB-22 | 不为低基数、低查询频率字段建索引（如 `file_size`、`file_path` 一般不需要） |
| DB-23 | 索引命名遵循第二节 |

---

## 七、查询与读写规范

| # | 规则 |
| --- | --- |
| DB-30 | 优先使用 MyBatis-Plus 的 `LambdaQueryWrapper` / `BaseMapper` 方法；复杂查询可用自定义 SQL（`CLAUDE.md` 第 5.8 条） |
| DB-31 | 禁止在循环中逐条查询（N+1），批量场景用一次查询 + 内存分组（`CLAUDE.md` 第 5.9 条） |
| DB-32 | 写操作用事务保护（`@Transactional`）；跨表一致性场景明确事务边界 |
| DB-33 | 事务方法中**禁止远程调用**（如 IMAP 下载）长时间占用连接——本项目下载与入库分离，先落盘再写记录 |
| DB-34 | SQLite 开启 **WAL 模式**，兼顾读写并发与崩溃恢复（架构风险 RK7） |
| DB-35 | 启动时若 `app.db` 存在但损坏，**不静默重建**，保留副本并明确报错 |

---

## 八、安全与敏感数据

| # | 规则 |
| --- | --- |
| DB-40 | **授权码不得明文入库**：写入前经 Windows DPAPI 加密，读出后解密使用（架构 D7） |
| DB-41 | 查询结果不得直接回传前端：授权码字段接口层一律不回显明文，只返回“已保存”标识 |
| DB-42 | 日志中禁止打印授权码、邮箱完整凭据（错误信息需脱敏） |
| DB-43 | `app.db` 文件权限为仅当前 Windows 用户可读（安装器/程序启动时设置） |
| DB-44 | 数据库文件不得提交进版本库（`.gitignore` 忽略 `data/`） |

---

## 九、与 CLAUDE.md 的对应关系

| CLAUDE.md 条款 | 本规范对应 |
| --- | --- |
| 第 3 节：数据库设计须遵循 database-rules | 本文件即是 |
| 第 5.8 条：优先 MyBatis-Plus，复杂查询可自定义 SQL | DB-30 |
| 第 5.9 条：禁止循环内大量单条查询（N+1） | DB-31 |
| “禁止创建物理外键”（评审阶段要求） | DB-02、第三节 |

---

## 十、变更记录

| 日期 | 变更 |
| --- | --- |
| 2026-11-30 | 创建规范；经确认：沿用禁止物理外键、采用 schema.sql + 启动自校验 |
| 2026-11-30 | 评审修正：§五 示例唯一索引补 `folder`（D2-①），再补 `save_dir` 成四列（E2）；§四、DB-20、DB-34 的需求编号统一到详版（R10/R25），风险编号改 RK7 |
