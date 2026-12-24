package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_analysis", autoResultMap = true)
public class HotspotAnalysisPO {
    @TableId
    private Long id;
    private String articleId;
    private Integer inputRevision;
    private String origin;
    private String model;
    private String promptVersion;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object receiptIds;
    private String relevance;
    private String category;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object tags;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object subjects;
    private String titleZh;
    private String summaryZh;
    private String reasonZh;
    private BigDecimal score;
    private Boolean selected;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object output;
    private LocalDateTime createdAt;
}
