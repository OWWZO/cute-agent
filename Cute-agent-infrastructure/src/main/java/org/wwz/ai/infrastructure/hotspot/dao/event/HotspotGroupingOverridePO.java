package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_grouping_override")
public class HotspotGroupingOverridePO {
    @TableId
    private String articleId;
    private String mode;
    private String reason;
    private String actor;
    private LocalDateTime createdAt;
}
