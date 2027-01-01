package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "runtime_llm_calls", autoResultMap = true)
public class HotspotReceiptPO {
    @TableId(value = "legacy_id", type = IdType.AUTO)
    private Long id;
    private String logicalKey;
    private String service;
    @TableField("model_name")
    private String model;
    private String callKind;
    private String purpose;
    private String subject;
    private String status;
    private Integer statusCode;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object request;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object response;
    private String requestId;
    @TableField(value = "`usage`", typeHandler = JsonValueTypeHandler.class)
    private Object usage;
    private BigDecimal cost;
    private String currency;
    private String costBasis;
    private String error;
    private Integer attempts;
    private LocalDateTime createdAt;
    private LocalDateTime receivedAt;
    private LocalDateTime completedAt;
    private LocalDateTime updatedAt;
}
