package org.wwz.ai.infrastructure.memory.file;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/** 034 审计第3阶段：ngram MATCH 资格、布尔查询串与 LIKE 通配符转义。 */
public class JdbcMemoryIndexServiceSearchTest {

    @Test
    public void likeWildcardsEscaped() {
        Assert.assertEquals("100\\%\\_\\\\", JdbcMemoryIndexService.escapeLike("100%_\\"));
    }

    @Test
    public void ngramRequiresTwoCharsPerTerm() {
        Assert.assertTrue(JdbcMemoryIndexService.ngramEligible(List.of("记忆", "search")));
        Assert.assertFalse(JdbcMemoryIndexService.ngramEligible(List.of("茶")));
        Assert.assertFalse(JdbcMemoryIndexService.ngramEligible(List.of("记忆", "茶")));
        Assert.assertFalse(JdbcMemoryIndexService.ngramEligible(List.of()));
    }

    @Test
    public void booleanQueryQuotesTerms() {
        Assert.assertEquals("\"记忆\" \"a\\\"b\"",
                JdbcMemoryIndexService.booleanFulltextQuery(List.of("记忆", "a\"b")));
    }
}
