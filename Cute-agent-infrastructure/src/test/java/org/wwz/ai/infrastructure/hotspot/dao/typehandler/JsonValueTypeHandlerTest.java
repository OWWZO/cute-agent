package org.wwz.ai.infrastructure.hotspot.dao.typehandler;

import org.junit.Assert;
import org.junit.Test;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class JsonValueTypeHandlerTest {

    private final JsonValueTypeHandler handler = new JsonValueTypeHandler();

    @Test
    public void serializesObjectsAndScalarsAsValidJson() throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);

        handler.setNonNullParameter(statement, 1, "hello", null);
        handler.setNonNullParameter(statement, 2, Map.of("a", 1), null);

        verify(statement).setString(1, "\"hello\"");
        verify(statement).setString(2, "{\"a\":1}");
    }

    @Test
    public void parsesJsonObjectsAndScalarStrings() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getString("object")).thenReturn("{\"a\":1}");
        when(resultSet.getString("text")).thenReturn("\"hello\"");
        when(resultSet.getString("number")).thenReturn("42");
        when(resultSet.getString("empty")).thenReturn(null);

        Assert.assertEquals(Map.of("a", 1), handler.getNullableResult(resultSet, "object"));
        Assert.assertEquals("hello", handler.getNullableResult(resultSet, "text"));
        Assert.assertEquals(42, handler.getNullableResult(resultSet, "number"));
        Assert.assertNull(handler.getNullableResult(resultSet, "empty"));
    }
}
