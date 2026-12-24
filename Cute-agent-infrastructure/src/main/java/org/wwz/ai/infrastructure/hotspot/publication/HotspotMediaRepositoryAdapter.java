package org.wwz.ai.infrastructure.hotspot.publication;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaRepository;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotMediaRepositoryAdapter implements HotspotMediaRepository {

    private final JdbcTemplate jdbc;

    public HotspotMediaRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public boolean isRevoked(String urlHash, Instant now) {
        if (urlHash == null || urlHash.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(1) FROM hotspot_media_revocation r
                WHERE r.url_hash = ? AND r.expires_at > ?
                  AND NOT EXISTS (SELECT 1 FROM hotspot_media_display d WHERE d.url_hash = r.url_hash)
                """, Integer.class, urlHash, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        return count != null && count > 0;
    }
}
