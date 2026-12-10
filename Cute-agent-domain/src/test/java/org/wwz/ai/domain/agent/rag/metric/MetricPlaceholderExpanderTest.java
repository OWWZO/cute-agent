package org.wwz.ai.domain.agent.rag.metric;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;

import java.util.List;
import java.util.Map;

/** 指标占位符展开：引号感知、未知编码、模型归属与默认过滤提示。 */
public class MetricPlaceholderExpanderTest {

    @Test
    public void expandsPlaceholderOutsideLiterals() {
        ChatMetric metric = metric("sales_amount", "pay_amount - refund_amount",
                "sales_detail", null);

        MetricPlaceholderExpander.ExpandedSql result = MetricPlaceholderExpander.expand(
                "select metric:sales_amount from sales_detail",
                Map.of("sales_amount", metric));

        Assert.assertEquals("select (pay_amount - refund_amount) from sales_detail", result.sql());
        Assert.assertEquals(List.of("sales_amount"), result.metricCodes());
        Assert.assertTrue(result.warnings().isEmpty());
    }

    @Test
    public void keepsLiteralTextUntouched() {
        ChatMetric metric = metric("sales_amount", "pay_amount", "orders", null);

        String sql = "select note from orders where note = 'metric:sales_amount'";
        MetricPlaceholderExpander.ExpandedSql result =
                MetricPlaceholderExpander.expand(sql, Map.of("sales_amount", metric));

        Assert.assertEquals(sql, result.sql());
        Assert.assertTrue(result.metricCodes().isEmpty());
    }

    @Test
    public void rejectsUnknownMetric() {
        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> MetricPlaceholderExpander.expand(
                        "select metric:nope from orders", Map.of()));

        Assert.assertTrue(error.getMessage().contains("未登记的指标：nope"));
    }

    @Test
    public void rejectsMetricFromUnusedModel() {
        ChatMetric metric = metric("gross_margin", "revenue - cost", "cost_detail", null);

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> MetricPlaceholderExpander.expand(
                        "select metric:gross_margin from orders",
                        Map.of("gross_margin", metric)));

        Assert.assertTrue(error.getMessage().contains("属于模型 cost_detail"));
    }

    @Test
    public void warnsWhenDeclaredFilterMissing() {
        ChatMetric metric = metric("sales_amount", "pay_amount", "orders", "status <> 'cancelled'");

        MetricPlaceholderExpander.ExpandedSql result = MetricPlaceholderExpander.expand(
                "select metric:sales_amount from orders",
                Map.of("sales_amount", metric));

        Assert.assertEquals(1, result.warnings().size());
        Assert.assertTrue(result.warnings().get(0).contains("status <> 'cancelled'"));
    }

    @Test
    public void matchesMetricCodeCaseInsensitively() {
        ChatMetric metric = metric("Sales_Amount", "pay_amount", "orders", null);

        MetricPlaceholderExpander.ExpandedSql result = MetricPlaceholderExpander.expand(
                "select METRIC:sales_amount from orders",
                Map.of("Sales_Amount", metric));

        Assert.assertEquals("select (pay_amount) from orders", result.sql());
        Assert.assertEquals(List.of("Sales_Amount"), result.metricCodes());
    }

    private ChatMetric metric(String code, String formula, String modelCode, String defaultFilter) {
        ChatMetric metric = new ChatMetric();
        metric.setMetricCode(code);
        metric.setModelCode(modelCode);
        metric.setFormula(formula);
        metric.setDefaultFilter(defaultFilter);
        return metric;
    }
}
