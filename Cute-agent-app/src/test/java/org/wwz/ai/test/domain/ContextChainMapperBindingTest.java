package org.wwz.ai.test.domain;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;

/**
 * context_chain Mapper XML 绑定回归（spec 034 第 4 批：旧会话搜索读面已退役，
 * 只保留上下文链装配语句）。
 */
public class ContextChainMapperBindingTest {

    private static final String NAMESPACE = "org.wwz.ai.infrastructure.dao.cute.IContextChainDao";

    @Test
    public void shouldParseContextChainMapper() throws Exception {
        Configuration configuration = parse("mybatis/mapper/context_chain_mapper.xml");
        Assert.assertTrue(configuration.hasStatement(NAMESPACE + ".selectAssemblyRows"));
        Assert.assertTrue(configuration.hasStatement(NAMESPACE + ".selectChainRowsBySession"));
        Assert.assertTrue(configuration.hasStatement(NAMESPACE + ".insertRuntimeMessage"));
        Assert.assertFalse(configuration.hasStatement(NAMESPACE + ".scanTerms"));
        Assert.assertFalse(configuration.hasStatement(NAMESPACE + ".searchFullTextByUserId"));
    }

    private Configuration parse(String resource) throws Exception {
        Configuration configuration = new Configuration();
        try (InputStream input = new ClassPathResource(resource).getInputStream()) {
            XMLMapperBuilder builder = new XMLMapperBuilder(
                    input, configuration, resource, configuration.getSqlFragments());
            builder.parse();
        }
        return configuration;
    }
}
