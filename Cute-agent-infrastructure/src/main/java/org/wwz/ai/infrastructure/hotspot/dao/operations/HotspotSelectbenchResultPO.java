package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

@Data
@TableName("hotspot_selectbench_result")
public class HotspotSelectbenchResultPO {
    private Long runId;
    private String model;
    private String caseId;
    private String title;
    private String stratum;
    private String gold;
    private String decision;
    private BigDecimal score;
    private String relevance;
    private String category;
    private String reason;
    private Long receiptId;
    private String error;
}
