package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_fact")
public class HotspotFactPO {
    @TableId
    private Long id;
    private String publicId;
    private Long storyId;
    private String title;
    private String subject;
    private String action;
    private String object;
    private String conditions;
    private LocalDateTime occurredAt;
    private Boolean manual;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
