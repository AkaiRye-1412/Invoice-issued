package com.invoice.grabber.service.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 落盘行为：目录按到达时间分、同名不加覆盖、失败不留半截文件。
 */
class FileSaverTest {

    private static final long NOV_10 = LocalDate.of(2026, 11, 10).atStartOfDay(ZoneId.systemDefault())
            .toInstant().toEpochMilli();

    @TempDir
    Path root;

    private static InputStream bytes(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("按到达时间落到 年/月 目录，内容是写进去的那份字节")
    void savesIntoYearMonthFolder() throws Exception {
        byte[] pdf = "%PDF-1.7 hello".getBytes(StandardCharsets.UTF_8);

        SavedFile saved = new FileSaver().save(root, NOV_10, "发票.pdf", 1, new ByteArrayInputStream(pdf));

        assertEquals("2026/11/发票.pdf", saved.relativePath());
        assertEquals("发票.pdf", saved.fileName());
        assertEquals(pdf.length, saved.size());
        assertTrue(Files.exists(root.resolve("2026/11/发票.pdf")));
        assertArrayEquals(pdf, Files.readAllBytes(saved.path()));
    }

    @Test
    @DisplayName("同名且同大小：判为同一份内容，不写新文件也不产生 (1) 副本")
    void sameNameAndSizeIsReused() throws Exception {
        FileSaver saver = new FileSaver();
        byte[] pdf = "%PDF-1.7 same invoice".getBytes(StandardCharsets.UTF_8);

        SaveOutcome first = saver.saveOrReuse(root, NOV_10, "发票.pdf", 1, new ByteArrayInputStream(pdf));
        SaveOutcome second = saver.saveOrReuse(root, NOV_10, "发票.pdf", 1, new ByteArrayInputStream(pdf));

        assertFalse(first.duplicate());
        assertEquals("2026/11/发票.pdf", first.file().relativePath());

        assertTrue(second.duplicate(), "同名同大小应判为重复");
        assertEquals("2026/11/发票.pdf", second.file().relativePath(), "复用原文件，而不是 发票(1).pdf");
        try (var files = Files.list(root.resolve("2026/11"))) {
            assertEquals(List.of("发票.pdf"), files.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    @DisplayName("同名但大小不同：不算重复，仍另存为 (1)")
    void sameNameDifferentSizeIsKept() throws Exception {
        FileSaver saver = new FileSaver();
        saver.saveOrReuse(root, NOV_10, "发票.pdf", 1, bytes("短内容"));

        SaveOutcome second = saver.saveOrReuse(root, NOV_10, "发票.pdf", 1, bytes("这条内容明显更长一些"));

        assertFalse(second.duplicate(), "大小不同不能判成同一份");
        assertEquals("发票(1).pdf", second.file().fileName());
    }

    @Test
    @DisplayName("复用时也不留临时文件")
    void reuseLeavesNoTempFile() throws Exception {
        FileSaver saver = new FileSaver();
        saver.saveOrReuse(root, NOV_10, "发票.pdf", 1, bytes("A"));

        saver.saveOrReuse(root, NOV_10, "发票.pdf", 1, bytes("A"));

        try (var files = Files.list(root.resolve("2026/11"))) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "临时文件必须清干净");
        }
    }

    @Test
    @DisplayName("同一轮里的同名附件自动加序号，不互相覆盖")
    void sameNameInOneRunGetsSequence() throws Exception {
        FileSaver saver = new FileSaver();

        SavedFile first = saver.save(root, NOV_10, "发票.pdf", 1, bytes("A"));
        SavedFile second = saver.save(root, NOV_10, "发票.pdf", 1, bytes("B"));

        assertEquals("发票.pdf", first.fileName());
        assertEquals("发票(1).pdf", second.fileName());
        assertEquals("A", Files.readString(first.path()));
        assertEquals("B", Files.readString(second.path()));
    }

    @Test
    @DisplayName("目录里已有的同名文件也算占用（含库里无记录的历史文件）")
    void existingFileOnDiskGetsSequence() throws Exception {
        Path dir = root.resolve("2026/11");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("发票.pdf"), "旧文件");

        SavedFile saved = new FileSaver().save(root, NOV_10, "发票.pdf", 1, bytes("新文件"));

        assertEquals("发票(1).pdf", saved.fileName());
        assertEquals("旧文件", Files.readString(dir.resolve("发票.pdf")), "旧文件不能被改写");
    }

    @Test
    @DisplayName("写入失败：不留下目标文件，也不留下临时文件")
    void failedWriteLeavesNothingBehind() throws Exception {
        InputStream broken = new InputStream() {
            private int served;

            @Override
            public int read() throws IOException {
                if (served++ < 8) {
                    return 'x';
                }
                throw new IOException("模拟网络中断");
            }
        };

        assertThrows(IOException.class,
                () -> new FileSaver().save(root, NOV_10, "发票.pdf", 1, broken));

        Path dir = root.resolve("2026/11");
        if (Files.exists(dir)) {
            try (var files = Files.list(dir)) {
                assertEquals(List.of(), files.toList(), "目录里不该残留任何文件");
            }
        }
    }

    @Test
    @DisplayName("上一轮残留的临时文件会被清掉，但新写的不会被动")
    void cleansStaleTempFiles() throws Exception {
        Path dir = root.resolve("2026/11");
        Files.createDirectories(dir);
        Path stale = dir.resolve(".invoice-grab-old.tmp");
        Files.writeString(stale, "半截内容");
        Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - 2 * 60 * 60 * 1000L));

        Path fresh = dir.resolve(".invoice-grab-new.tmp");
        Files.writeString(fresh, "另一个实例正在写");

        new FileSaver().save(root, NOV_10, "发票.pdf", 1, bytes("A"));

        assertFalse(Files.exists(stale), "足够旧的临时文件应被清理");
        assertTrue(Files.exists(fresh), "太新的临时文件不能动");
    }
}
