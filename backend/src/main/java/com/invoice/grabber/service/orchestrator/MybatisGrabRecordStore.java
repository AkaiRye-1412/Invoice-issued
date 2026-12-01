package com.invoice.grabber.service.orchestrator;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.invoice.grabber.entity.GrabRecordEntity;
import com.invoice.grabber.mapper.GrabRecordMapper;

/**
 * {@link GrabRecordStore} 的数据库实现（MyBatis-Plus）。
 *
 * <p>只做两件事：一次批量查"已抓过"的附件与其路径、逐条写入成功记录。所有 SQL 都由 Wrapper 生成，
 * 没有手写字符串——去重条件一旦写错（尤其是漏掉 {@code save_dir}）不会报错，
 * 只会安静地少下载一批，所以这里刻意让条件与唯一索引逐列对应。
 */
@Service
public class MybatisGrabRecordStore implements GrabRecordStore {

    private static final Logger log = LoggerFactory.getLogger("app.business");

    private final GrabRecordMapper mapper;

    public MybatisGrabRecordStore(GrabRecordMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Map<String, String> grabbedFiles(String saveDir, String folder) {
        List<GrabRecordEntity> rows = mapper.selectList(Wrappers.<GrabRecordEntity>lambdaQuery()
                .select(GrabRecordEntity::getMailUid, GrabRecordEntity::getAttachmentId,
                        GrabRecordEntity::getFilePath)
                .eq(GrabRecordEntity::getSaveDir, saveDir)
                .eq(GrabRecordEntity::getFolder, folder));

        Map<String, String> files = new HashMap<>(Math.max(16, rows.size() * 2));
        for (GrabRecordEntity row : rows) {
            if (row.getMailUid() == null || row.getAttachmentId() == null) {
                continue;
            }
            files.put(GrabRecordStore.keyOf(row.getMailUid(), row.getAttachmentId()), row.getFilePath());
        }
        log.info("[去重] 目录 {} 的 {} 已有 {} 条记录", saveDir, folder, files.size());
        return files;
    }

    @Override
    public Map<String, String> grabbedInvoiceNos(String saveDir, String folder) {
        List<GrabRecordEntity> rows = mapper.selectList(Wrappers.<GrabRecordEntity>lambdaQuery()
                .select(GrabRecordEntity::getInvoiceNo, GrabRecordEntity::getFilePath)
                .eq(GrabRecordEntity::getSaveDir, saveDir)
                .eq(GrabRecordEntity::getFolder, folder)
                .isNotNull(GrabRecordEntity::getInvoiceNo));

        Map<String, String> numbers = new HashMap<>(Math.max(16, rows.size() * 2));
        for (GrabRecordEntity row : rows) {
            if (row.getInvoiceNo() == null || row.getInvoiceNo().isBlank()) {
                continue;
            }
            numbers.put(row.getInvoiceNo().trim(), row.getFilePath());
        }
        log.info("[去重] 目录 {} 的 {} 已有 {} 个发票号码", saveDir, folder, numbers.size());
        return numbers;
    }

    @Override
    public void save(GrabRecord record) {
        GrabRecordEntity entity = new GrabRecordEntity();
        entity.setSaveDir(record.saveDir());
        entity.setFolder(record.folder());
        entity.setMailUid(record.mailUid());
        entity.setAttachmentId(record.attachmentId());
        entity.setFileName(record.fileName());
        entity.setFilePath(record.filePath());
        entity.setFileSize(record.fileSize());
        entity.setSavedAt(record.savedAt());
        entity.setInvoiceNo(record.invoiceNo());
        entity.setCreatedAt(record.savedAt());
        entity.setUpdatedAt(record.savedAt());

        // 先删后插 = 覆盖（不手写 ON CONFLICT）：文件被删后重新抓会第二次写同一个键，
        // 直接 insert 会撞 uk_grab_mail_attach，把成功的下载记成失败。
        mapper.delete(Wrappers.<GrabRecordEntity>lambdaQuery()
                .eq(GrabRecordEntity::getSaveDir, record.saveDir())
                .eq(GrabRecordEntity::getFolder, record.folder())
                .eq(GrabRecordEntity::getMailUid, record.mailUid())
                .eq(GrabRecordEntity::getAttachmentId, record.attachmentId()));
        mapper.insert(entity);
    }
}
