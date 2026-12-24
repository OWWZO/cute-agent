package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_story_digest", autoResultMap = true)
public class HotspotStoryDigestPO {
    private Long storyId;
    private Integer version;
    private String digest;
    private Long receiptId;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object articleIds;
    private String inputsHash;
    private LocalDateTime createdAt;
}
