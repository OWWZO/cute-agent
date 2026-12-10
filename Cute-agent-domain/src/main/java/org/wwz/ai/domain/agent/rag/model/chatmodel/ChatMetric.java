package org.wwz.ai.domain.agent.rag.model.chatmodel;

import lombok.Data;

import java.io.Serializable;

/**
 * 可命名的业务指标。
 * <p>与 {@link ChatModelSchema#getMetricFormula()} 的分工：列级公式描述“这一列怎么算”，
 * 指标描述“一个业务口径”，允许引用同一模型内的多个列。</p>
 */
@Data
public class ChatMetric implements Serializable {
    private static final long serialVersionUID = 6610284186633419124L;
    private Long id;
    /** 全局唯一的指标编码，SQL 中以 {@code metric:<code>} 引用。 */
    private String metricCode;
    private String displayName;
    /** 同义词，逗号分隔。 */
    private String synonyms;
    /** 指标归属的模型编码。 */
    private String modelCode;
    /** SQL 口径表达式，例如 {@code pay_amount - refund_amount}。 */
    private String formula;
    /** 默认聚合方式：sum/count/avg/min/max。 */
    private String aggregation;
    private String unit;
    /** 时间口径列，例如 {@code order_date}。 */
    private String timeColumn;
    /** 口径默认过滤，例如 {@code status <> 'cancelled'}。 */
    private String defaultFilter;
    private String description;
    /** 1 启用 / 0 停用；管理端列表可见停用项，取数工具只读启用项。 */
    private Integer status;
}
