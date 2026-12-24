package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_fact_article", autoResultMap = true)
public class HotspotFactArticlePO {
    private Long factId;
    private String articleId;
    private String role;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object evidence;
    private Boolean manual;
    private LocalDateTime createdAt;
}
