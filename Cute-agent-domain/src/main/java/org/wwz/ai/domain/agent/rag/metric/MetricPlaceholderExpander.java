package org.wwz.ai.domain.agent.rag.metric;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 把 SQL 中的 {@code metric:<code>} 占位符替换为指标口径表达式。
 * <p>只替换引号（{@code '} / {@code "} / {@code `}）与 {@code --} 行注释之外的占位符，
 * 避免误伤字符串字面量；未知编码直接失败，不猜、不忽略。</p>
 */
public final class MetricPlaceholderExpander {

    private static final String PREFIX = "metric:";

    private MetricPlaceholderExpander() {
    }

    /** 展开结果。{@code warnings} 只做提示，不阻断执行。 */
    public record ExpandedSql(String sql, List<String> metricCodes, List<String> warnings) {

        /** SQL 是否真的发生了变化。 */
        public boolean expanded() {
            return !metricCodes.isEmpty();
        }
    }

    /**
     * @param sql           模型手写的 SQL；为 null/空时原样返回
     * @param metricsByCode 指标编码（大小写不敏感）到指标的映射
     */
    public static ExpandedSql expand(String sql, Map<String, ChatMetric> metricsByCode) {
        if (StringUtils.isBlank(sql) || !sql.toLowerCase(Locale.ROOT).contains(PREFIX)) {
            return new ExpandedSql(sql, List.of(), List.of());
        }
        Map<String, ChatMetric> index = indexByCode(metricsByCode);

        StringBuilder out = new StringBuilder(sql.length() + 32);
        Set<String> codes = new LinkedHashSet<>();
        Set<String> warned = new LinkedHashSet<>();
        List<String> warnings = new ArrayList<>();
        char quote = 0;
        int i = 0;
        while (i < sql.length()) {
            char current = sql.charAt(i);
            if (quote != 0) {
                out.append(current);
                if (current == '\\' && quote == '\'' && i + 1 < sql.length()) {
                    out.append(sql.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (current == quote) {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                        out.append(quote);
                        i += 2;
                        continue;
                    }
                    quote = 0;
                }
                i++;
                continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                quote = current;
                out.append(current);
                i++;
                continue;
            }
            if (current == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int blockEnd = sql.indexOf("*/", i + 2);
                if (blockEnd < 0) {
                    out.append(sql, i, sql.length());
                    break;
                }
                out.append(sql, i, blockEnd + 2);
                i = blockEnd + 2;
                continue;
            }
            if (current == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-'
                    && (i == 0 || Character.isWhitespace(sql.charAt(i - 1)))) {
                int lineEnd = sql.indexOf('\n', i);
                if (lineEnd < 0) {
                    out.append(sql, i, sql.length());
                    break;
                }
                out.append(sql, i, lineEnd + 1);
                i = lineEnd + 1;
                continue;
            }
            if (sql.regionMatches(true, i, PREFIX, 0, PREFIX.length())) {
                int start = i + PREFIX.length();
                int end = start;
                while (end < sql.length() && isCodeChar(sql.charAt(end))) {
                    end++;
                }
                if (end > start) {
                    String code = sql.substring(start, end);
                    ChatMetric metric = index.get(code.toLowerCase(Locale.ROOT));
                    if (metric == null) {
                        throw new IllegalArgumentException("未登记的指标：" + code);
                    }
                    codes.add(metric.getMetricCode());
                    out.append('(').append(metric.getFormula()).append(')');
                    warnMissingFilter(metric, sql, warned, warnings);
                    i = end;
                    continue;
                }
            }
            out.append(current);
            i++;
        }

        String expanded = out.toString();
        verifyModelOwnership(sql, codes, index);
        return new ExpandedSql(expanded, List.copyOf(codes), List.copyOf(warnings));
    }

    /** 指标必须归属于 SQL 里出现的模型，否则公式里的列一定解析不到。 */
    private static void verifyModelOwnership(String sql,
                                             Set<String> codes,
                                             Map<String, ChatMetric> index) {
        for (String code : codes) {
            ChatMetric metric = index.get(code.toLowerCase(Locale.ROOT));
            if (metric == null || StringUtils.isBlank(metric.getModelCode())) {
                continue;
            }
            Pattern pattern = Pattern.compile("\\b" + Pattern.quote(metric.getModelCode()) + "\\b",
                    Pattern.CASE_INSENSITIVE);
            if (!pattern.matcher(sql).find()) {
                throw new IllegalArgumentException("指标 " + metric.getMetricCode()
                        + " 属于模型 " + metric.getModelCode() + "，但 SQL 未使用该模型");
            }
        }
    }

    private static void warnMissingFilter(ChatMetric metric,
                                          String sql,
                                          Set<String> warned,
                                          List<String> warnings) {
        String filter = metric.getDefaultFilter();
        if (StringUtils.isBlank(filter) || !warned.add(metric.getMetricCode())) {
            return;
        }
        if (!normalize(sql).contains(normalize(filter))) {
            warnings.add("指标 " + metric.getMetricCode() + " 声明了口径过滤 \"" + filter
                    + "\"，SQL 中未出现；如需口径一致请补上");
        }
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    private static boolean isCodeChar(char value) {
        return Character.isLetterOrDigit(value) || value == '_';
    }

    private static Map<String, ChatMetric> indexByCode(Map<String, ChatMetric> metricsByCode) {
        Map<String, ChatMetric> index = new LinkedHashMap<>();
        if (metricsByCode == null) {
            return index;
        }
        for (Map.Entry<String, ChatMetric> entry : metricsByCode.entrySet()) {
            ChatMetric metric = entry.getValue();
            String code = metric == null ? entry.getKey() : metric.getMetricCode();
            if (StringUtils.isNotBlank(code)) {
                index.put(code.toLowerCase(Locale.ROOT), metric);
            }
        }
        return index;
    }
}
