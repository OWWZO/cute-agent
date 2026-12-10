package org.wwz.ai.trigger.http.admin.vo;

import lombok.Data;

/**
 * 指标管理端响应。
 */
@Data
public class ChatMetricRespVO {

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
