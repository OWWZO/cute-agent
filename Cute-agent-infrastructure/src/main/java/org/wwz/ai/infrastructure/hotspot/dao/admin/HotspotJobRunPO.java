package org.wwz.ai.infrastructure.hotspot.dao.admin;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "scheduler_job_runs", autoResultMap = true)
public class HotspotJobRunPO {
    @TableId
    private Long id;
    private String job;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String status;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object detail;
    private String error;
}
