package org.wwz.ai.test.scheduler;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

/**
 * spec 034 第 9 批 T094：预留域只登记契约不建表；
 * 外部事件/订阅旧表已收编删除（旧表名清单以迁移 DROP 为准，见第 10 批
 * LegacySchemaPurgeTest 全量核对，本测试只核对 batch9 迁移的收编动作）。
 */
public class ReservedDomainsSchemaTest {

    private static final List<String> RESERVED_TABLE_PREFIXES = List.of(
            "activity_", "goals_", "spaces_spaces", "spaces_action_invocations",
            "spaces_proposals", "spaces_user_state", "spaces_file_artifact_identities",
            "ideas", "self_improvement_", "runtime_workflow_",
            "media_descriptions", "media_locations", "media_exif_values",
            "device_contacts", "device_calendar_events", "device_call_log",
            "device_upload_sessions", "device_data_sync_state",
            "runtime_message_reactions", "client_rendering_capabilities");

    @Test
    public void schemaHasNoReservedDomainTables() throws IOException {
        String schema = read("db/schema.sql");
        for (String prefix : RESERVED_TABLE_PREFIXES) {
            Pattern create = Pattern.compile(
                    "(?m)^CREATE TABLE IF NOT EXISTS " + Pattern.quote(prefix));
            Assert.assertFalse("预留域不应建表: " + prefix, create.matcher(schema).find());
        }
    }

    @Test
    public void externalEventLegacyTablesAreRetired() throws IOException {
        String migration = read("db/migrations/20270101_034_batch9_product_domains.sql");
        // batch9 迁移恰好 DROP 两张旧表（外部事件 + 事件订阅），且订阅收编进 scheduler_jobs。
        long drops = migration.lines()
                .filter(line -> line.trim().startsWith("DROP TABLE IF EXISTS "))
                .count();
        Assert.assertEquals(2, drops);
        Assert.assertTrue(migration.contains("'event_subscription'"));
        Assert.assertTrue(migration.contains("INSERT IGNORE INTO scheduler_jobs"));
        Assert.assertTrue(migration.contains("INSERT IGNORE INTO runtime_work_items"));
    }

    private static String read(String path) throws IOException {
        ClassPathResource resource = new ClassPathResource(path);
        return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
}
