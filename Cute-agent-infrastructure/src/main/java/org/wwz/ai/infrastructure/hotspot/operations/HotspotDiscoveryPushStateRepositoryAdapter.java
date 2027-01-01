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
                "SELECT `value` FROM user_preferences WHERE preference_scope = 'discovery_push' AND `key` = ?",
                String.class, key);
        if (rows.isEmpty() || rows.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(JSON.parse(rows.get(0)));
    }

    @Override
    public void save(String key, Object value) {
        jdbc.update("""
                INSERT INTO user_preferences
                    (preference_id, owner_user_id, preference_key, preference_value_json,
                     preference_scope, `key`, `value`, updated_at)
                VALUES (UUID(), NULL, ?, CAST(? AS JSON), 'discovery_push', ?, CAST(? AS JSON),
                        UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE `value` = VALUES(`value`),
                    preference_value_json = VALUES(preference_value_json),
                    updated_at = UTC_TIMESTAMP(3)
                """, key, JSON.toJSONString(value), key, JSON.toJSONString(value));
    }
}
