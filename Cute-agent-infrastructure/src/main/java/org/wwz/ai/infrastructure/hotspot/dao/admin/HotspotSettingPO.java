package org.wwz.ai.infrastructure.hotspot.dao.admin;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "user_preferences", autoResultMap = true)
public class HotspotSettingPO {
    @TableId("`key`")
    private String key;
    @TableField(value = "`value`", typeHandler = JsonValueTypeHandler.class)
    private Object value;
    private String preferenceScope = "hotspot_setting";
    private String preferenceKey;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object preferenceValueJson;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
