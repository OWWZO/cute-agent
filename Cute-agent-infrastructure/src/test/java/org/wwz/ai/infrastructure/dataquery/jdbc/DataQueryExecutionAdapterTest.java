package org.wwz.ai.infrastructure.dataquery.jdbc;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.infrastructure.dataquery.provider.jdbc.JdbcDataProvider;
import org.wwz.ai.infrastructure.dataquery.provider.jdbc.JdbcQueryRequest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** explain：固定前缀、固定行数上限，不接受调用方传入 EXPLAIN ANALYZE。 */
public class DataQueryExecutionAdapterTest {

    @Test
    public void explainUsesFixedPrefixAndRowCap() throws Exception {
        JdbcDataProvider provider = mock(JdbcDataProvider.class);
        when(provider.queryData(any())).thenReturn(new SqlExecutionResult());
        DataQueryExecutionAdapter adapter = new DataQueryExecutionAdapter(provider, properties());

        adapter.explain("select 1");

        ArgumentCaptor<JdbcQueryRequest> request = ArgumentCaptor.forClass(JdbcQueryRequest.class);
        verify(provider).queryData(request.capture());
        Assert.assertEquals("explain select 1", request.getValue().getSql());
        Assert.assertEquals(50, request.getValue().getLimit());
    }

    @Test
    public void explainRejectsBlankSql() {
        DataQueryExecutionAdapter adapter =
                new DataQueryExecutionAdapter(mock(JdbcDataProvider.class), properties());

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> adapter.explain("  "));

        Assert.assertTrue(error.getMessage().contains("SQL 不能为空"));
    }

    private JdbcDataSourceProperties properties() {
        JdbcDataSourceProperties properties = new JdbcDataSourceProperties();
        properties.setType("mysql");
        properties.setHost("127.0.0.1");
        properties.setPort(3306);
        properties.setSchema("demo");
        return properties;
    }
}
