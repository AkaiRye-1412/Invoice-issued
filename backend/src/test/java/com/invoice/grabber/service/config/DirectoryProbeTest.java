package com.invoice.grabber.service.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;

/** 保存目录探测：真写一个探针文件再删，覆盖 06 X5。 */
class DirectoryProbeTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("可写目录通过，且不留下探针文件")
    void writableDirPassesAndCleansUp() throws IOException {
        assertDoesNotThrow(() -> DirectoryProbe.requireWritable(tempDir.toString()));
        try (Stream<Path> left = Files.list(tempDir)) {
            assertEquals(0, left.count());
        }
    }

    @Test
    @DisplayName("目录不存在 → 5001（不自动创建）")
    void missingDirRejected() {
        Path missing = tempDir.resolve("nope");
        BizException ex = assertThrows(BizException.class, () -> DirectoryProbe.requireWritable(missing.toString()));
        assertEquals(ErrorCode.SAVE_DIR_UNAVAILABLE, ex.getCode());
        assertTrue(ex.getMessage().contains("目录不存在"));
        assertTrue(Files.notExists(missing), "不应顺带创建目录");
    }

    @Test
    @DisplayName("指向文件而非文件夹 → 5001")
    void filePathRejected() throws IOException {
        Path file = Files.writeString(tempDir.resolve("a.txt"), "x");
        BizException ex = assertThrows(BizException.class, () -> DirectoryProbe.requireWritable(file.toString()));
        assertTrue(ex.getMessage().contains("不是文件夹"));
    }

    @Test
    @DisplayName("非法路径字符 → 5001 而不是 500")
    void invalidPathRejected() {
        BizException ex = assertThrows(BizException.class, () -> DirectoryProbe.requireWritable("D:\\bad\0dir"));
        assertEquals(ErrorCode.SAVE_DIR_UNAVAILABLE, ex.getCode());
    }
}
