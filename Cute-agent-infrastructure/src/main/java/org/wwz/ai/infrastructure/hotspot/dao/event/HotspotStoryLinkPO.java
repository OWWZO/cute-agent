package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_story_link")
public class HotspotStoryLinkPO {
    private Long storyId;
    private Long otherId;
    private String relation;
    private LocalDateTime createdAt;
}
