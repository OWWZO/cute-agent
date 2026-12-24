package org.wwz.ai.infrastructure.hotspot.dao.report;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_report", autoResultMap = true)
public class HotspotReportPO {
    @TableId
    private Long id;
    private String kind;
    @TableField("`key`")
    private String key;
    private LocalDateTime windowStart;
    private LocalDateTime windowEnd;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object content;
    private LocalDateTime generatedAt;
    private Integer issueNumber;
    private Integer revision;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
