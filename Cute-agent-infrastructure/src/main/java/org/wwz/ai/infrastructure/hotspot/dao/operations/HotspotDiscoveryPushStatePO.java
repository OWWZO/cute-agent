package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "user_preferences", autoResultMap = true)
public class HotspotDiscoveryPushStatePO {
    @TableId("`key`")
    private String key;
    @TableField(value = "`value`", typeHandler = JsonValueTypeHandler.class)
    private Object value;
    private String preferenceScope = "discovery_push";
    private String preferenceKey;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object preferenceValueJson;
    private LocalDateTime updatedAt;
}
