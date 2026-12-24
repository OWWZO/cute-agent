package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_editorial_override", autoResultMap = true)
public class HotspotEditorialOverridePO {
    @TableId
    private String articleId;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object fields;
    private String visibility;
    private String reason;
    private Integer version;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
