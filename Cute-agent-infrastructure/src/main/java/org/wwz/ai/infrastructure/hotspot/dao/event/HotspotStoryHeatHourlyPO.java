package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("hotspot_story_heat_hourly")
public class HotspotStoryHeatHourlyPO {
    private Long storyId;
    @TableField("`hour`")
    private LocalDateTime hour;
    private BigDecimal heat;
    private Integer participants;
    private String cohort;
    private Boolean complete;
}
