package org.wwz.ai.infrastructure.hotspot.dao.source;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "scheduler_job_runs", autoResultMap = true)
public class HotspotFetchRunPO {
    @TableId
    private Long id;
    private String sourceId;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String status;
    private Integer foundCount;
    private Integer newCount;
    private String error;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object detail;
}
