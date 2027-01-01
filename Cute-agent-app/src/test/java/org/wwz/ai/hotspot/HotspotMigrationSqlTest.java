package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class HotspotMigrationSqlTest {

    private static final Pattern TABLE_PATTERN = Pattern.compile(
            "(?m)^CREATE TABLE IF NOT EXISTS (hotspot_[a-z0-9_]+)");
    private static final List<String> MIGRATIONS = List.of(
            "db/migrations/20261223_hotspot_core.sql",
            "db/migrations/20261224_hotspot_events_reports.sql",
            "db/migrations/20261225_hotspot_admin_infra.sql",
            "db/migrations/20261226_hotspot_publication_time.sql",
            "db/migrations/20261227_hotspot_report_candidates_lock.sql");

    @Test
    public void migrationsCoverAll49TablesAndAreIdempotent() throws IOException {
        Set<String> tables = new HashSet<>();
        int hotspotNgramIndexes = 0;

        for (String migration : MIGRATIONS) {
            String sql = read(migration);
            tables.addAll(tables(sql));
            hotspotNgramIndexes += count(sql, "FULLTEXT KEY ft_hotspot_search_");
            Assert.assertFalse(migration + " contains non-idempotent CREATE TABLE",
                    sql.contains("CREATE TABLE hotspot_"));
        }

        Assert.assertEquals(49, tables.size());
        Assert.assertEquals(3, hotspotNgramIndexes);
    }

    @Test
    public void schemaSnapshotContainsEveryMigrationTableAndNgramIndex() throws IOException {
        String schema = read("db/schema.sql");
        Set<String> migrationTables = new HashSet<>();
        for (String migration : MIGRATIONS) {
            migrationTables.addAll(tables(read(migration)));
        }

        Set<String> schemaTables = tables(schema);
        // spec 034 第8批：30 张热点产品表已迁 feed/ingest/media/eval 分域，schema 中 hotspot_* 清零
        Assert.assertEquals(0, schemaTables.size());
        Assert.assertTrue(migrationTables.containsAll(schemaTables));
        Assert.assertEquals(49, migrationTables.size() - schemaTables.size());
        Assert.assertEquals(4, count(schema, "FULLTEXT KEY ft_search_"));
    }

    private static Set<String> tables(String sql) {
        Set<String> tables = new HashSet<>();
        Matcher matcher = TABLE_PATTERN.matcher(sql);
        while (matcher.find()) {
            tables.add(matcher.group(1));
        }
        return tables;
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static String read(String path) throws IOException {
        ClassPathResource resource = new ClassPathResource(path);
        return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
}
