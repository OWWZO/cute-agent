package org.wwz.ai.domain.agent.adapter.port;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 通用文件记录端口（阶段3，5.8）：一张 {@code file_record} 管所有
 * 用户文件，purpose 区分场景，status 走 pending→ready/failed/expired。
 * Java 回答你是谁、能不能、成没成；字节真相在 Python Home。
 */
public interface FileRecordPort {

    @Value
    @Builder(toBuilder = true)
    class FileRecord {
        String id;
        String ownerId;
        String purpose;
        String sessionId;
        String name;
        String homePath;
        Long size;
        String hash;
        String status;
        String metaJson;
        LocalDateTime createdAt;
        LocalDateTime updatedAt;
    }

    void insert(FileRecord record);

    FileRecord findById(String id);

    void updateStatus(String id, String status, String homePath, Long size,
                      String hash, String metaJson);

    /** 超时 pending（关页面未确认对账用），按创建时间升序限量。 */
    List<FileRecord> listPendingBefore(LocalDateTime before, int limit);
}
