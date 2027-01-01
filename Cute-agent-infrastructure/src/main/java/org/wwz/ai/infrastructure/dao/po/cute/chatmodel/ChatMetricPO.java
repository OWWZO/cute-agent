package org.wwz.ai.infrastructure.dao.po.cute.chatmodel;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 业务指标持久化对象。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("data_metrics")
public class ChatMetricPO implements Serializable {

    private static final long serialVersionUID = 2183922152082555473L;

    private Long id;
    private String metricCode;
    private String displayName;
    private String synonyms;
    private String modelCode;
    private String formula;
    private String aggregation;
    private String unit;
    private String timeColumn;
    private String defaultFilter;
    private String description;
    /** 1 启用 / 0 停用。 */
    private Integer status;
}
