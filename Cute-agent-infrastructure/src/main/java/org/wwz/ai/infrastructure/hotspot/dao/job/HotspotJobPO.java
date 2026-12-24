package org.wwz.ai.infrastructure.hotspot.dao.job;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_job", autoResultMap = true)
public class HotspotJobPO {
    @TableId
    private Long id;
    private String queue;
    private String dedupeKey;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object payload;
    private Integer priority;
    private String status;
    private Integer attempts;
    private Integer maxAttempts;
    private LocalDateTime availableAt;
    private LocalDateTime lockedAt;
    private String lockedBy;
    private LocalDateTime leaseExpiresAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime finishedAt;
}
