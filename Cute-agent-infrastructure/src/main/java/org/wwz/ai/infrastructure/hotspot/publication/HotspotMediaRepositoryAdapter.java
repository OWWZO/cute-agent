package org.wwz.ai.infrastructure.hotspot.publication;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaDisplayRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaRepository;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotMediaRepositoryAdapter
        implements HotspotMediaRepository, HotspotMediaDisplayRepository {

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

    @Override
    public List<String> listTranslationBodyHtml(String articleId, int minRevision) {
        return jdbc.queryForList("""
                SELECT body_html FROM hotspot_translation
                WHERE article_id = ? AND lang = 'zh' AND revision >= ? AND body_html IS NOT NULL
                """, String.class, articleId, minRevision);
    }

    @Override
    public Map<String, String> listDisplays(String articleId) {
        Map<String, String> out = new LinkedHashMap<>();
        jdbc.query("SELECT url_hash, url FROM hotspot_media_display WHERE article_id = ?",
                rs -> {
                    out.put(rs.getString("url_hash"), rs.getString("url"));
                }, articleId);
        return out;
    }

    @Override
    public Set<String> listDisplayedHashesElsewhere(Collection<String> urlHashes, String articleId) {
        Set<String> out = new LinkedHashSet<>();
        if (urlHashes == null || urlHashes.isEmpty()) {
            return out;
        }
        List<Object> args = new ArrayList<>(urlHashes);
        args.add(articleId);
        String marks = String.join(",", Collections.nCopies(urlHashes.size(), "?"));
        jdbc.query("SELECT DISTINCT url_hash FROM hotspot_media_display WHERE url_hash IN ("
                        + marks + ") AND article_id <> ?",
                rs -> {
                    out.add(rs.getString("url_hash"));
                }, args.toArray());
        return out;
    }

    @Override
    public void deleteDisplays(String articleId, Collection<String> urlHashes) {
        if (urlHashes == null || urlHashes.isEmpty()) {
            return;
        }
        List<Object> args = new ArrayList<>();
        args.add(articleId);
        args.addAll(urlHashes);
        String marks = String.join(",", Collections.nCopies(urlHashes.size(), "?"));
        jdbc.update("DELETE FROM hotspot_media_display WHERE article_id = ? AND url_hash IN ("
                + marks + ")", args.toArray());
    }

    @Override
    public void insertDisplays(String articleId, Map<String, String> hashToUrl) {
        if (hashToUrl == null || hashToUrl.isEmpty()) {
            return;
        }
        List<Object[]> batch = new ArrayList<>();
        for (Map.Entry<String, String> entry : hashToUrl.entrySet()) {
            batch.add(new Object[]{entry.getKey(), articleId, entry.getValue()});
        }
        jdbc.batchUpdate("""
                INSERT INTO hotspot_media_display (url_hash, article_id, url)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE url = VALUES(url)
                """, batch);
    }

    @Override
    public void revoke(Collection<String> urlHashes, Instant expiresAt) {
        if (urlHashes == null || urlHashes.isEmpty()) {
            return;
        }
        LocalDateTime expiry = LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC);
        List<Object[]> batch = new ArrayList<>();
        for (String hash : urlHashes) {
            batch.add(new Object[]{hash, expiry});
        }
        jdbc.batchUpdate("""
                INSERT INTO hotspot_media_revocation (url_hash, expires_at)
                VALUES (?, ?)
                ON DUPLICATE KEY UPDATE expires_at = GREATEST(expires_at, VALUES(expires_at))
                """, batch);
    }

    @Override
    public void deleteRevocations(Collection<String> urlHashes) {
        if (urlHashes == null || urlHashes.isEmpty()) {
            return;
        }
        List<Object> args = new ArrayList<>(urlHashes);
        String marks = String.join(",", Collections.nCopies(urlHashes.size(), "?"));
        jdbc.update("DELETE FROM hotspot_media_revocation WHERE url_hash IN (" + marks + ")",
                args.toArray());
    }
}
