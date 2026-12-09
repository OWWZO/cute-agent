package org.wwz.ai.domain.agent.rag.model.chatmodel;

import lombok.Data;

import java.io.Serializable;

/**
 * 问数模型字段元数据实体。
 * <p>字段注释、同义词、类型和召回开关共同构成 schema RAG 的可检索知识。</p>
 */
@Data
public class ChatModelSchema implements Serializable {
    private static final long serialVersionUID = -6284827149526794290L;
    private Long id;
    private String modelCode;
    private String columnId;
    private String columnName;
    private String columnComment;
    private String fewShot;
    private String dataType;
    private String synonyms;
    private String vectorUuid;
    /** 默认召回：0 否 / 1 是。 */
    private int defaultRecall;
    /** 智能分析建议：-1 禁止 / 0 默认 / 1 建议。 */
    private int analyzeSuggest;
    /** 口径公式，例如 {@code pay_amount - refund_amount}；空表示没有计算口径。 */
    private String metricFormula;
    /** 默认聚合方式：sum/count/avg/min/max。 */
    private String aggregation;
    /** 默认过滤条件，例如 {@code status <> 'cancelled'}。 */
    private String defaultFilter;
    /** 是否时间字段：0 否 / 1 是。 */
    private int isTimeField;
    private Integer yn;

}
