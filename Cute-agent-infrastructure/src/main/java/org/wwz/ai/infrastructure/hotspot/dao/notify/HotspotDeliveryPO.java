package org.wwz.ai.infrastructure.hotspot.dao.notify;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_delivery", autoResultMap = true)
public class HotspotDeliveryPO {
    @TableId
    private Long id;
    private String targetKey;
    private String subjectKind;
    private String subjectId;
    private String dedupeKey;
    private String status;
    private Integer attempts;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object payload;
    private String response;
    private LocalDateTime createdAt;
    private LocalDateTime sentAt;
    private LocalDateTime updatedAt;
}
