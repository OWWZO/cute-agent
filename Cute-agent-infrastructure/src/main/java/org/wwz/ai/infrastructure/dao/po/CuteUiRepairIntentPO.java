package org.wwz.ai.infrastructure.dao.po;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * cute-ui 修复意图表 PO。
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class CuteUiRepairIntentPO {

    private Long id;
    private String sessionId;
    private String messageId;
    private String programHash;
    private Integer intentIndex;
    private String searchText;
    private String replaceText;
    private String model;
    private LocalDateTime createdAt;
}
