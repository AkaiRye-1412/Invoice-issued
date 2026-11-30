package com.invoice.grabber.service.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;

/**
 * 保存目录可用性探测（04 §3.3 业务规则 2、06 X5）。
 *
 * <p>不只判断"目录存在"：{@code Files.isWritable} 在 Windows 上只查 ACL，
 * 遇到只读卷、被占用的网络盘、组策略限制时仍会返回 true。
 * 因此实际写一个探针文件再删掉——"能写进去"才算可写。
 *
 * <p>不自动创建目录：契约写的是"必须存在且可写"，建目录会让用户以为路径已被接受。
 */
public final class DirectoryProbe {

    private static final String PROBE_PREFIX = ".invoice-grab-write-test";
    private static final String PROBE_SUFFIX = ".tmp";

    private DirectoryProbe() {
    }

    /**
     * @throws BizException {@code 5001}（HTTP 200 + 非 0 code），消息带具体路径与原因
     */
    public static void requireWritable(String rawDir) {
        Path dir;
        try {
            dir = Path.of(rawDir);
        } catch (InvalidPathException ex) {
            throw unavailable(rawDir, "路径包含非法字符");
        }
        if (!Files.exists(dir)) {
            throw unavailable(rawDir, "目录不存在");
        }
        if (!Files.isDirectory(dir)) {
            throw unavailable(rawDir, "该路径不是文件夹");
        }

        Path probe = null;
        try {
            probe = Files.createTempFile(dir, PROBE_PREFIX, PROBE_SUFFIX);
        } catch (IOException | SecurityException ex) {
            throw unavailable(rawDir, "没有写入权限");
        } finally {
            if (probe != null) {
                try {
                    Files.deleteIfExists(probe);
                } catch (IOException ignored) {
                    // 探针删不掉不影响结论：写入本身已经成功；残留文件极难出现，且下次会被覆盖命名
                }
            }
        }
    }

    private static BizException unavailable(String dir, String reason) {
        return new BizException(ErrorCode.SAVE_DIR_UNAVAILABLE,
                "保存目录不可用（" + reason + "）：" + dir);
    }
}
