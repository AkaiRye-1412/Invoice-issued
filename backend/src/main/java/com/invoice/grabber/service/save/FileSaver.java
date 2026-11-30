package com.invoice.grabber.service.save;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * M5 文件落盘：决定目录与文件名，把字节写到磁盘（01 §二 M5）。
 *
 * <p>三个必须守住的点：
 * <ol>
 *   <li><b>归档目录用到达时间</b>（{@code 保存根目录/年/月}，R11）。月份取的是邮件的
 *       {@code INTERNALDATE}，与 M3 筛选同源——否则会出现"11 月筛出来的邮件落到 10 月目录"。</li>
 *   <li><b>不覆盖</b>（R12）：同名文件已存在就 {@code 原名(1).pdf}；判重范围包含目录里已有的文件
 *       与本轮已落盘的文件（{@link #reserved}），避免同轮多封邮件的同名附件互相覆盖。</li>
 *   <li><b>不产生半截文件</b>：先写同目录临时文件，写完再原子改名。中途失败只留一个会被清理的
 *       {@code .tmp}，不会留下"看起来正常但内容截断"的 PDF。</li>
 * </ol>
 */
public final class FileSaver {

    /** 临时文件前缀：与本项目其它文件区分，便于异常退出的清理。 */
    private static final String TEMP_PREFIX = ".invoice-grab-";
    private static final String TEMP_SUFFIX = ".tmp";

    /** 超过这个年龄的残留临时文件才会被清理，避免误删另一个实例正在写的文件。 */
    private static final long STALE_TEMP_MILLIS = 60 * 60 * 1000L;

    /** 本轮已占用的相对路径（含刚写入的），用于"同轮同名"判重。 */
    private final Set<String> reserved = ConcurrentHashMap.newKeySet();

    /** 本轮已清理过残留临时文件的目录，避免每次都扫目录。 */
    private final Set<Path> cleaned = ConcurrentHashMap.newKeySet();

    private final ZoneId zone;

    public FileSaver() {
        this(ZoneId.systemDefault());
    }

    FileSaver(ZoneId zone) {
        this.zone = zone;
    }

    /** 每轮开始调用：清掉上一轮的占用记录（临时文件残留另有年龄保护）。 */
    public void beginRun() {
        reserved.clear();
        cleaned.clear();
    }

    /**
     * 保存一个附件（不管内容是否重复都写新文件，重复时按重名规则加序号）。
     *
     * @param root         保存根目录（配置里的原值）
     * @param receivedAt   邮件到达时间毫秒，决定 {@code 年/月}
     * @param originalName 原始附件名，可空（为空用 {@code 附件<序号>.pdf}）
     * @param index        附件序号
     * @param in           已解码的字节流，由本方法负责读到 EOF（不负责关闭）
     */
    public SavedFile save(Path root, long receivedAt, String originalName, int index, InputStream in)
            throws IOException {
        return write(root, receivedAt, originalName, index, in, false).file();
    }

    /**
     * 保存一个附件，但**同名且同大小视为同一份内容**：直接复用盘上那个文件，不写新文件。
     *
     * <p>为什么要有这一层（2026-11-30 用户确认）：同一张发票被重复投递时（如 12306 把同一份
     * PDF 发两封邮件），两封邮件的 UID 不同，按 {@code (mail_uid, attachment_id)} 去重判不出来，
     * 结果盘上多出一份 {@code 发票(1).pdf}。这层按"内容指纹 = 文件名 + 字节数"判，
     * 与 UID 无关。
     *
     * <p>比对放在**字节到手之后**：BODYSTRUCTURE 给的 size 是 base64 编码后的长度，
     * 与落盘字节数不是一回事，拿它当大小会永远判不中（所以宁可先下到临时文件再比）。
     */
    public SaveOutcome saveOrReuse(Path root, long receivedAt, String originalName, int index,
            InputStream in) throws IOException {
        return write(root, receivedAt, originalName, index, in, true);
    }

    private SaveOutcome write(Path root, long receivedAt, String originalName, int index, InputStream in,
            boolean reuseSameContent) throws IOException {
        String year = String.valueOf(yearOf(receivedAt));
        String month = String.format("%02d", monthOf(receivedAt));
        Path dir = root.resolve(year).resolve(month);
        Files.createDirectories(dir);
        cleanStaleTempFiles(dir);

        String baseName = FileNameSanitizer.sanitize(originalName, index);
        Path temp = dir.resolve(TEMP_PREFIX + UUID.randomUUID() + TEMP_SUFFIX);

        long size;
        try {
            size = Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }

        String yearMonth = year + "/" + month + "/";
        if (reuseSameContent) {
            Path same = sameContentFile(dir, baseName, size);
            if (same != null) {
                deleteQuietly(temp);
                return SaveOutcome.reused(new SavedFile(same, yearMonth + baseName, baseName, size));
            }
        }

        String fileName = uniqueName(dir, baseName);
        String relative = yearMonth + fileName;
        Path target = dir.resolve(fileName);
        try {
            move(temp, target);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(temp);
            // 没写成功就归还这个名字，否则同轮后续同名附件会被迫多加一个序号
            reserved.remove(target.normalize().toString());
            throw e;
        }
        return SaveOutcome.written(new SavedFile(target, relative, fileName, size));
    }

    /**
     * 目录里是否已经有一模一样的内容：文件名相同（清洗后的基名）且字节数相同。
     *
     * <p>只在基名上比，不去枚举 {@code 名字(1).pdf} 这类历史副本——那种副本正是本方法要避免再产生的。
     * 下载是单线程顺序执行，不会出现"另一个线程正写到一半"的同名文件。
     */
    private static Path sameContentFile(Path dir, String baseName, long size) {
        Path candidate = dir.resolve(baseName);
        if (!Files.isRegularFile(candidate)) {
            return null;
        }
        try {
            return Files.size(candidate) == size ? candidate : null;
        } catch (IOException e) {
            // 读不到大小就当它不是同一份，宁可多存一份也不要误判成重复而丢文件
            return null;
        }
    }

    int yearOf(long millis) {
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).getYear();
    }

    int monthOf(long millis) {
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).getMonthValue();
    }

    /** 同目录同名 → {@code 原名(n).扩展名}，n 从 1 递增；命中即占用，防止同轮并发覆盖。 */
    String uniqueName(Path dir, String fileName) {
        String candidate = fileName;
        int sequence = 0;
        while (true) {
            String key = dir.resolve(candidate).normalize().toString();
            if (!reserved.contains(key) && !Files.exists(dir.resolve(candidate))) {
                reserved.add(key);
                return candidate;
            }
            sequence++;
            if (sequence > 9999) {
                throw new IllegalStateException("同一目录下同名文件过多，无法生成唯一文件名：" + fileName);
            }
            candidate = FileNameSanitizer.withSequence(fileName, sequence);
        }
    }

    private void move(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // 同一目录内极少发生；退化为普通移动，仍然是"写完之后才出现目标文件"
            Files.move(temp, target);
        }
    }

    /** 清理上次异常退出留下的临时文件（只清够旧的，避免影响正在写入的另一个实例）。 */
    private void cleanStaleTempFiles(Path dir) {
        if (!cleaned.add(dir)) {
            return;
        }
        long threshold = System.currentTimeMillis() - STALE_TEMP_MILLIS;
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> {
                String name = p.getFileName().toString();
                return name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX);
            }).filter(p -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis() < threshold;
                } catch (IOException e) {
                    return false;
                }
            }).forEach(FileSaver::deleteQuietly);
        } catch (IOException ignored) {
            // 清理失败不影响本次保存
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 残留临时文件不致命
        }
    }
}
