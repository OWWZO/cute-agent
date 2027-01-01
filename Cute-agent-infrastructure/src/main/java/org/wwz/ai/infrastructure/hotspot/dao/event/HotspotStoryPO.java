package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_stories")
public class HotspotStoryPO {
    @TableId
    private Long id;
    private String publicId;
    private String title;
    private LocalDateTime firstReportAt;
    private LocalDateTime latestAt;
    private String digest;
    private LocalDateTime digestUpdatedAt;
    private Integer digestVersion;
    private String summary;
    private Long mergedInto;
    private Integer version;
    private String origin;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
