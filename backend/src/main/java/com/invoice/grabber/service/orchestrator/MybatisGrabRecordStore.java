package com.invoice.grabber.service.orchestrator;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.invoice.grabber.entity.GrabRecordEntity;
import com.invoice.grabber.mapper.GrabRecordMapper;

/**
 * {@link GrabRecordStore} 的数据库实现（MyBatis-Plus）。
 *
 * <p>只做两件事：一次批量查去重集合、逐条插入成功记录。所有 SQL 都由 Wrapper 生成，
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
    public Set<String> grabbedKeys(String saveDir, String folder) {
        List<GrabRecordEntity> rows = mapper.selectList(Wrappers.<GrabRecordEntity>lambdaQuery()
                .select(GrabRecordEntity::getMailUid, GrabRecordEntity::getAttachmentId)
                .eq(GrabRecordEntity::getSaveDir, saveDir)
                .eq(GrabRecordEntity::getFolder, folder));

        Set<String> keys = new HashSet<>(Math.max(16, rows.size() * 2));
        for (GrabRecordEntity row : rows) {
            if (row.getMailUid() == null || row.getAttachmentId() == null) {
                continue;
            }
            keys.add(GrabRecordStore.keyOf(row.getMailUid(), row.getAttachmentId()));
        }
        log.info("[去重] 目录 {} 的 {} 已有 {} 条记录", saveDir, folder, keys.size());
        return keys;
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
        entity.setCreatedAt(record.savedAt());
        entity.setUpdatedAt(record.savedAt());
        mapper.insert(entity);
    }
}
