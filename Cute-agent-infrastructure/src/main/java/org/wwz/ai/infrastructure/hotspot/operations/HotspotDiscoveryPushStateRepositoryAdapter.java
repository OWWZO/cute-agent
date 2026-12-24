package org.wwz.ai.infrastructure.hotspot.operations;

import com.alibaba.fastjson.JSON;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.HotspotDiscoveryPushStateRepository;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotDiscoveryPushStateRepositoryAdapter
        implements HotspotDiscoveryPushStateRepository {

    private final JdbcTemplate jdbc;

    public HotspotDiscoveryPushStateRepositoryAdapter(
            @Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public Optional<Object> find(String key) {
        List<String> rows = jdbc.queryForList(
                "SELECT `value` FROM hotspot_discovery_push_state WHERE `key` = ?",
                String.class, key);
        if (rows.isEmpty() || rows.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(JSON.parse(rows.get(0)));
    }

    @Override
    public void save(String key, Object value) {
        jdbc.update("""
                INSERT INTO hotspot_discovery_push_state (`key`, `value`, updated_at)
                VALUES (?, ?, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE `value` = VALUES(`value`), updated_at = UTC_TIMESTAMP(3)
                """, key, JSON.toJSONString(value));
    }
}
