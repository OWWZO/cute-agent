package org.wwz.ai.trigger.http.admin.vo;

import lombok.Data;

/**
 * 指标新增/更新请求。
 */
@Data
public class ChatMetricUpsertReqVO {

    /** 更新时必填；新增时忽略。 */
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
    /** 1 启用 / 0 停用；新增时缺省为 1，更新时缺省保持原值。 */
    private Integer status;
}
