package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_work_items")
public class HotspotTranslationAttemptPO {
    @TableId
    private String articleId;
    private Integer revision;
    private Integer attempts;
    private String outcome;
    private String reason;
    private LocalDateTime updatedAt;
    private String workClass = "translation";
    private String source = "scheduler";
    private String state;
}
