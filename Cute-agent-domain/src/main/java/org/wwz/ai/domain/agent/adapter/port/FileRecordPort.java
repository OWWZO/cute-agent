package org.wwz.ai.domain.agent.adapter.port;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 通用文件记录端口（阶段3，5.8）：一张 {@code runtime_resources} 管所有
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

    /**
     * 幂等插入：同 id 已存在时不重复插入并返回 {@code false}
     * （确定性 id 的重放靠此识别），真插入返回 {@code true}。
     * 失败抛异常，不静默。
     */
    boolean insert(FileRecord record);

    FileRecord findById(String id);

    /**
     * 状态机 CAS 迁移：仅当当前状态等于 {@code expectedStatus} 时
     * 才迁到 {@code status} 并返回 {@code true}；终态
     * （ready/failed/expired）不可被 confirm 再迁走。
     */
    boolean transitionStatus(String id, String expectedStatus, String status,
                             String homePath, Long size,
                             String hash, String metaJson);

    /** 确定性记录 id：同一捕获重放得到同一 id，配合幂等插入去重。 */
    static String deterministicId(String key) {
        return java.util.UUID.nameUUIDFromBytes(
                key.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /** 超时 pending（关页面未确认对账用），按创建时间升序限量。 */
    List<FileRecord> listPendingBefore(LocalDateTime before, int limit);
}
