package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_ingest_event", autoResultMap = true)
public class HotspotIngestEventPO {
    @TableId
    private Long id;
    private String client;
    private String kind;
    private String status;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object summary;
    private String error;
    private LocalDateTime createdAt;
}
