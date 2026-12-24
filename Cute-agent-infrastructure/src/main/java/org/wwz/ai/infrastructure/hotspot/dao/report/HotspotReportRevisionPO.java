package org.wwz.ai.infrastructure.hotspot.dao.report;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_report_revision", autoResultMap = true)
public class HotspotReportRevisionPO {
    private Long reportId;
    private Integer revision;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object content;
    private LocalDateTime generatedAt;
    private String reason;
}
