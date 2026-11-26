package org.wwz.ai.infrastructure.dataquery.jdbc.dialect;

import org.junit.Test;
import org.wwz.ai.infrastructure.dataquery.jdbc.dialect.mysql.MysqlDialect;

import java.sql.Connection;
import java.sql.Statement;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** fetchSize 与 maxRows 必须是两个上限：20k 的配置不能被 10k 的 fetchSize 静默砍半。 */
public class JdbcDialectStatementLimitsTest {

    @Test
    public void maxRowsIsNotClampedByFetchSize() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        new MysqlDialect().createStatement(connection, 20_000, 20_000);

        verify(statement).setFetchSize(JdbcDialect.DEFAULT_FETCH_SIZE);
        verify(statement).setMaxRows(20_000);
    }

    @Test
    public void maxRowsHasItsOwnHardCap() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        new MysqlDialect().createStatement(connection, 1_000, 10_000_000);

        verify(statement).setMaxRows(JdbcDialect.MAX_RESULT_ROWS);
    }

    @Test
    public void legacyTwoArgumentCallKeepsPreviousBehaviour() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        new MysqlDialect().createStatement(connection, 2_000);

        verify(statement).setFetchSize(2_000);
        verify(statement).setMaxRows(2_000);
    }
}
