package com.invoice.grabber.service.orchestrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.invoice.grabber.entity.GrabRecordEntity;
import com.invoice.grabber.mapper.GrabRecordMapper;

/**
 * {@link MybatisGrabRecordStore} 的真 SQL 测试。
 *
 * <p>去重条件漏掉 {@code save_dir} 不会报错，只会在换目录后安静地不再下载——
 * 这种错只有真跑一遍 SQL 才抓得住，所以这里不用 mock，直接起一个临时 SQLite 库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MybatisGrabRecordStoreTest {

    private static final Path BASE = createBase();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.base-dir", BASE::toString);
    }

    @Autowired
    private GrabRecordStore store;

    @Autowired
    private GrabRecordMapper mapper;

    @BeforeEach
    void clean() {
        mapper.delete(Wrappers.<GrabRecordEntity>emptyWrapper());
    }

    @AfterAll
    static void cleanup() throws IOException {
        if (!Files.exists(BASE)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(BASE)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 临时目录清不掉不影响测试结论
                }
            });
        }
    }

    @Test
    @DisplayName("去重按保存目录与文件夹隔离")
    void dedupIsScopedBySaveDirAndFolder() {
        String dir = BASE.resolve("invoices").toString();
        store.save(record(dir, "INBOX", 100L, "1:发票.pdf"));

        Map<String, String> sameScope = store.grabbedFiles(dir, "INBOX");
        assertEquals("2026/11/a.pdf", sameScope.get(GrabRecordStore.keyOf(100L, "1:发票.pdf")),
                "记录要带出相对路径，编排层靠它判断文件还在不在");

        assertFalse(store.grabbedFiles(BASE.resolve("other").toString(), "INBOX")
                .containsKey(GrabRecordStore.keyOf(100L, "1:发票.pdf")), "换目录后应视为未抓过");
        assertFalse(store.grabbedFiles(dir, "Sent")
                .containsKey(GrabRecordStore.keyOf(100L, "1:发票.pdf")), "别的文件夹不算已抓过");
    }

    @Test
    @DisplayName("同一附件再次写入是覆盖，不是报错（文件被删后重抓会走到这里）")
    void savingSameAttachmentOverwrites() {
        String dir = BASE.resolve("dup").toString();
        store.save(new GrabRecord(dir, "INBOX", 200L, "1:a.pdf", "a.pdf", "2026/11/a.pdf", 12L, 1L));
        store.save(new GrabRecord(dir, "INBOX", 200L, "1:a.pdf", "a.pdf", "2026/11/a.pdf", 34L, 2L));

        List<GrabRecordEntity> rows = mapper.selectList(Wrappers.<GrabRecordEntity>lambdaQuery()
                .eq(GrabRecordEntity::getSaveDir, dir));
        assertEquals(1, rows.size(), "同一键只应有 1 行");
        assertEquals(34L, rows.get(0).getFileSize());
        assertEquals(2L, rows.get(0).getSavedAt(), "重新抓之后时间戳应更新");
    }

    @Test
    @DisplayName("落盘字段原样入库，文件路径保持相对形式")
    void persistsAllFields() {
        String dir = BASE.resolve("fields").toString();
        store.save(new GrabRecord(dir, "INBOX", 300L, "2:statement.pdf",
                "statement(1).pdf", "2026/11/statement(1).pdf", 4096L, 1_700_000_000_000L));

        GrabRecordEntity row = mapper.selectOne(Wrappers.<GrabRecordEntity>lambdaQuery()
                .eq(GrabRecordEntity::getMailUid, 300L));
        assertEquals(dir, row.getSaveDir());
        assertEquals("INBOX", row.getFolder());
        assertEquals("2:statement.pdf", row.getAttachmentId());
        assertEquals("statement(1).pdf", row.getFileName());
        assertEquals("2026/11/statement(1).pdf", row.getFilePath());
        assertEquals(4096L, row.getFileSize());
        assertEquals(1_700_000_000_000L, row.getSavedAt());
        assertEquals(1_700_000_000_000L, row.getCreatedAt());
    }

    // -------------------------------------------------------------- 辅助

    private static GrabRecord record(String saveDir, String folder, long uid, String attachmentId) {
        return new GrabRecord(saveDir, folder, uid, attachmentId, "a.pdf", "2026/11/a.pdf", 12L,
                System.currentTimeMillis());
    }

    private static Path createBase() {
        try {
            return Files.createTempDirectory("invoice-grab-store-");
        } catch (IOException e) {
            throw new IllegalStateException("无法创建测试临时目录", e);
        }
    }
}
