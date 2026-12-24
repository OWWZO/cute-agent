package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_receipt_attempt", autoResultMap = true)
public class HotspotReceiptAttemptPO {
    @TableId
    private Long id;
    private Long receiptId;
    private Integer attempt;
    private String service;
    private String model;
    private String origin;
    private String status;
    private String requestId;
    @TableField(value = "`usage`", typeHandler = JsonValueTypeHandler.class)
    private Object usage;
    private BigDecimal cost;
    private String currency;
    private String costBasis;
    private Integer latencyMs;
    private String error;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private Boolean autoReleased;
}
