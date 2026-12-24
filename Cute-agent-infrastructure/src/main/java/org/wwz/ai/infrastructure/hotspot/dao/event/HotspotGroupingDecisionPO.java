package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_grouping_decision", autoResultMap = true)
public class HotspotGroupingDecisionPO {
    @TableId
    private Long id;
    private String articleId;
    private Long factId;
    private Long storyId;
    private String verdict;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object candidates;
    private Long receiptId;
    private LocalDateTime createdAt;
}
