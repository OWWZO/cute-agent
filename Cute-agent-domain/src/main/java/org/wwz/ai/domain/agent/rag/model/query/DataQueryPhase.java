package org.wwz.ai.domain.agent.rag.model.query;

/**
 * get_data 运行期可确认的阶段。
 *
 * <p>这里只登记 Java 侧能明确观察到的步骤，不根据“看起来像”推断选表/选列。
 * Python 当前的思考文本仍通过 {@code nl2sql_think} 透传。</p>
 */
public enum DataQueryPhase {

    PREPARE("prepare", "准备取数"),
    GENERATE_SQL("generate_sql", "生成 SQL"),
    EXECUTE_SQL("execute_sql", "执行查询"),
    WRITE_CSV("write_csv", "写入 CSV"),
    DONE("done", "完成"),
    FAILED("failed", "失败");

    private final String wireValue;
    private final String label;

    DataQueryPhase(String wireValue, String label) {
        this.wireValue = wireValue;
        this.label = label;
    }

    public String wireValue() {
        return wireValue;
    }

    public String label() {
        return label;
    }
}
