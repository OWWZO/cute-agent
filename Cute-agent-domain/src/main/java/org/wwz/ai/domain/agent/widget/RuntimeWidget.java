package org.wwz.ai.domain.agent.widget;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * widget 读模型（spec 034 第 5 批）：数据与交互状态分开存，
 * stateVersion 做 CAS，刷新后按 owner+session 重建一致。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RuntimeWidget {
    private String widgetId;
    private String ownerUserId;
    private String sessionId;
    private String messageId;
    private String kind;
    private String dataJson;
    private String stateJson;
    private Integer stateVersion;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
