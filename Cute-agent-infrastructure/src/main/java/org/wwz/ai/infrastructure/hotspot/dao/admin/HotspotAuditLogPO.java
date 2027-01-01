package org.wwz.ai.infrastructure.hotspot.dao.admin;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "runtime_events", autoResultMap = true)
public class HotspotAuditLogPO {
    @TableId(value = "event_seq", type = IdType.AUTO)
    private Long id;
    private String eventKind = "audit";
    private String eventName;
    private String visibility = "internal";
    private String source = "system";
    private String actor;
    private String action;
    private String subject;
    private String reason;
    @TableField(value = "`before`", typeHandler = JsonValueTypeHandler.class)
    private Object before;
    @TableField(value = "`after`", typeHandler = JsonValueTypeHandler.class)
    private Object after;
    private String requestId;
    private LocalDateTime createdAt;
}
