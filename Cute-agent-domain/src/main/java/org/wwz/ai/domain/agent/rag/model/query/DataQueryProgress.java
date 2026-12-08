package org.wwz.ai.domain.agent.rag.model.query;

/**
 * 一次 get_data 调用的阶段快照。
 *
 * <p>{@code think} 是截至当前的累计全文，不是增量片段；前端应替换而不是追加。
 * {@code sql} 在 SQL 生成后才有值，后续阶段需要保留上一次的值。</p>
 */
public record DataQueryProgress(DataQueryPhase phase, String think, String sql) {

    public static DataQueryProgress prepare() {
        return new DataQueryProgress(DataQueryPhase.PREPARE, null, null);
    }

    public static DataQueryProgress generateSql(String think) {
        return new DataQueryProgress(DataQueryPhase.GENERATE_SQL, think, null);
    }

    public static DataQueryProgress executeSql(String sql) {
        return new DataQueryProgress(DataQueryPhase.EXECUTE_SQL, null, sql);
    }

    public static DataQueryProgress writeCsv() {
        return new DataQueryProgress(DataQueryPhase.WRITE_CSV, null, null);
    }

    public static DataQueryProgress done() {
        return new DataQueryProgress(DataQueryPhase.DONE, null, null);
    }

    public static DataQueryProgress failed() {
        return new DataQueryProgress(DataQueryPhase.FAILED, null, null);
    }
}
