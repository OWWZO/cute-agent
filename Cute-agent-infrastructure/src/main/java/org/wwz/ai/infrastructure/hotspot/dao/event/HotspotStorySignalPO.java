package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_story_signals")
public class HotspotStorySignalPO {
    private Long storyId;
    private String articleId;
    private String participantKey;
    private String sourceId;
    private String kind;
    private LocalDateTime observedAt;
}
