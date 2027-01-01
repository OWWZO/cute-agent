package org.wwz.ai.infrastructure.dao.cute.po;

import lombok.Data;

import java.time.LocalDateTime;

/** agent_restart_checkpoints 行（阶段3，5.11）：主键 (session_id, kind)。 */
@Data
public class SessionStatePO {
    private String sessionId;
    private String kind;
    private String payloadJson;
    private Long version;
    private LocalDateTime updatedAt;
}
