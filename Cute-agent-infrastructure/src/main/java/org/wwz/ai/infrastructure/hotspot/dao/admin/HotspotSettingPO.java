package org.wwz.ai.infrastructure.hotspot.dao.admin;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_setting", autoResultMap = true)
public class HotspotSettingPO {
    @TableId("`key`")
    private String key;
    @TableField(value = "`value`", typeHandler = JsonValueTypeHandler.class)
    private Object value;
    private String updatedBy;
    private LocalDateTime updatedAt;
}
