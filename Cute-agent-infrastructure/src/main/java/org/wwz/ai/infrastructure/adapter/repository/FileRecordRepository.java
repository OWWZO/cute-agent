package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.adapter.port.FileRecordPort;
import org.wwz.ai.infrastructure.dao.cute.IFileRecordDao;
import org.wwz.ai.infrastructure.dao.cute.po.FileRecordPO;

import java.time.LocalDateTime;
import java.util.List;

/** {@link FileRecordPort} 的 MyBatis 实现（file_record 表）。 */
@Repository
@RequiredArgsConstructor
public class FileRecordRepository implements FileRecordPort {

    private final IFileRecordDao dao;

    @Override
    public void insert(FileRecord record) {
        dao.insert(toPo(record));
    }

    @Override
    public FileRecord findById(String id) {
        FileRecordPO po = dao.selectById(id);
        return po == null ? null : toRecord(po);
    }

    @Override
    public void updateStatus(String id, String status, String homePath, Long size,
                             String hash, String metaJson) {
        dao.updateStatus(id, status, homePath, size, hash, metaJson);
    }

    @Override
    public List<FileRecord> listPendingBefore(LocalDateTime before, int limit) {
        return dao.selectPendingBefore(before, limit).stream()
                .map(FileRecordRepository::toRecord).toList();
    }

    private static FileRecordPO toPo(FileRecord record) {
        FileRecordPO po = new FileRecordPO();
        po.setId(record.getId());
        po.setOwnerId(record.getOwnerId());
        po.setPurpose(record.getPurpose());
        po.setSessionId(record.getSessionId());
        po.setName(record.getName());
        po.setHomePath(record.getHomePath());
        po.setSize(record.getSize());
        po.setHash(record.getHash());
        po.setStatus(record.getStatus());
        po.setMetaJson(record.getMetaJson());
        return po;
    }

    private static FileRecord toRecord(FileRecordPO po) {
        return FileRecord.builder()
                .id(po.getId()).ownerId(po.getOwnerId()).purpose(po.getPurpose())
                .sessionId(po.getSessionId()).name(po.getName())
                .homePath(po.getHomePath()).size(po.getSize()).hash(po.getHash())
                .status(po.getStatus()).metaJson(po.getMetaJson())
                .createdAt(po.getCreatedAt()).updatedAt(po.getUpdatedAt())
                .build();
    }
}
