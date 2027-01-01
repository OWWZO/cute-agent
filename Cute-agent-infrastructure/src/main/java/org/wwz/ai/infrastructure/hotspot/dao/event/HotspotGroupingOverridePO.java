package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_grouping_overrides")
public class HotspotGroupingOverridePO {
    @TableId
    private String articleId;
    private String mode;
    private String reason;
    private String actor;
    private LocalDateTime createdAt;
}
