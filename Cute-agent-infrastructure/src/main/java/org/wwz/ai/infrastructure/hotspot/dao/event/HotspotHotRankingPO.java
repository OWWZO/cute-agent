package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_hot_ranking", autoResultMap = true)
public class HotspotHotRankingPO {
    @TableId
    private Long id;
    private LocalDateTime computedAt;
    private String ruleVersion;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object entries;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object evidence;
    private Boolean published;
}
