package org.wwz.ai.infrastructure.hotspot.dao.feedback;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "runtime_work_items", autoResultMap = true)
public class HotspotFeedbackSubmissionStatePO {
    @TableId
    private String sourceHash;
    @TableField(value = "submission_attempts", typeHandler = JsonValueTypeHandler.class)
    private Object attempts;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object submissions;
    private LocalDateTime expiresAt;
    private String workClass = "feedback_submission";
    private String source = "system";
    private String state = "waiting";
}
