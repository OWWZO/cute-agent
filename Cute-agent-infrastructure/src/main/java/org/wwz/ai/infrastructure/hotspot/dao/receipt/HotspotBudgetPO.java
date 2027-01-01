package org.wwz.ai.infrastructure.hotspot.dao.receipt;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_budgets")
public class HotspotBudgetPO {
    @TableId
    private String service;
    private Integer perMinute;
    private Integer perHour;
    private Integer perDay;
    private String note;
    private LocalDateTime updatedAt;
    private String budgetKey;
    private String periodKey = "hotspot";
}
