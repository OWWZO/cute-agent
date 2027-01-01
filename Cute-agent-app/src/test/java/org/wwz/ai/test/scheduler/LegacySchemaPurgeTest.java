package org.wwz.ai.test.scheduler;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * spec 034 第 10 批 T100：92 张旧表清零核对。
 * <p>退役清单唯一出处是 batch10 迁移的 DROP 语句（核心旧表 + 热点 49 张 +
 * 历史 bak 备份表）；本测试断言 schema.sql 不再建任何旧表、现行表全部属于
 * 分域前缀、mapper XML 不再引用旧表。历史迁移与 docs 中的旧表名不在核对范围。</p>
 */
public class LegacySchemaPurgeTest {

    private static final Pattern DROP = Pattern.compile("(?m)^DROP TABLE IF EXISTS ([a-z0-9_]+);");
    private static final Pattern CREATE = Pattern.compile("(?m)^CREATE TABLE IF NOT EXISTS ([a-z0-9_]+)");
    private static final List<String> DOMAIN_PREFIXES = List.of(
            "identity_", "agent_", "sessions", "runtime_", "memory_", "feed_", "ingest_",
            "media_", "scheduler_", "data_", "chat_", "eval_", "device_", "spaces_",
            "user_preferences");

    @Test
    public void legacyTablesArePurgedFromSchemaAndMappers() throws IOException {
        String migration = read("db/migrations/20270101_034_batch10_cleanup.sql");
        Set<String> retired = new LinkedHashSet<>();
        Matcher dropMatcher = DROP.matcher(migration);
        while (dropMatcher.find()) {
            retired.add(dropMatcher.group(1));
        }
        Assert.assertTrue("退役清单应覆盖 92 张旧表口径，实际 " + retired.size(),
                retired.size() >= 104);
        Assert.assertEquals("热点旧表应为 49 张", 49,
                retired.stream().filter(name -> name.startsWith("hotspot_")).count());

        String schema = read("db/schema.sql");
        List<String> currentTables = new ArrayList<>();
        Matcher createMatcher = CREATE.matcher(schema);
        while (createMatcher.find()) {
            currentTables.add(createMatcher.group(1));
        }
        Assert.assertFalse(currentTables.isEmpty());
        for (String table : currentTables) {
            Assert.assertFalse("schema.sql 不应再建旧表: " + table, retired.contains(table));
            Assert.assertTrue("现行表应属于分域前缀: " + table,
                    DOMAIN_PREFIXES.stream().anyMatch(table::startsWith));
        }
        Assert.assertTrue("cute-ui 修复意图应收编 runtime 域",
                currentTables.contains("runtime_cuteui_repair_intents"));

        Resource[] mappers = new PathMatchingResourcePatternResolver()
                .getResources("classpath:/mybatis/mapper/*.xml");
        Assert.assertTrue(mappers.length > 0);
        for (Resource mapper : mappers) {
            String xml = new String(mapper.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            for (String legacy : retired) {
                Assert.assertFalse("mapper " + mapper.getFilename() + " 不应引用旧表 " + legacy,
                        Pattern.compile("\\b" + Pattern.quote(legacy) + "\\b").matcher(xml).find());
            }
        }
    }

    private static String read(String path) throws IOException {
        return new String(new ClassPathResource(path).getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
    }
}
