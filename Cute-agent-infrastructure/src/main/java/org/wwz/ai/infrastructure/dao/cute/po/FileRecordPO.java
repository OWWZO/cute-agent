package org.wwz.ai.infrastructure.dao.cute.po;

import lombok.Data;

import java.time.LocalDateTime;

/** runtime_resources 行（阶段3，5.8）：通用文件记录，purpose 区分场景。 */
@Data
public class FileRecordPO {
    private String id;
    private String ownerId;
    private String purpose;
    private String sessionId;
    private String name;
    private String homePath;
    private Long size;
    private String hash;
    private String status;
    private String metaJson;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
