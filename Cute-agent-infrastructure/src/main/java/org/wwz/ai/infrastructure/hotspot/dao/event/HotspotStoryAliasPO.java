package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_story_alias")
public class HotspotStoryAliasPO {
    @TableId
    private String publicId;
    private Long storyId;
    private LocalDateTime createdAt;
}
