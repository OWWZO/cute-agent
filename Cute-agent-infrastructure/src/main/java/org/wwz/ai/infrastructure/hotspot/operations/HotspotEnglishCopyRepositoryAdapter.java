package org.wwz.ai.infrastructure.hotspot.operations;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.HotspotEnglishCopyRepository;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotEnglishCopyRepositoryAdapter implements HotspotEnglishCopyRepository {

    private final JdbcTemplate jdbc;

    public HotspotEnglishCopyRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public Map<String, String> findEnglish(List<String> zhTexts) {
        if (zhTexts == null || zhTexts.isEmpty()) {
            return Map.of();
        }
        String marks = String.join(",", Collections.nCopies(zhTexts.size(), "?"));
        Map<String, String> out = new LinkedHashMap<>();
        jdbc.query("SELECT zh, en FROM feed_content_variants WHERE zh IN (" + marks
                        + ") AND en IS NOT NULL",
                rs -> {
                    String zh = rs.getString("zh");
                    String en = rs.getString("en");
                    if (zh != null && en != null && !en.isBlank()) {
                        out.put(zh, en);
                    }
                }, zhTexts.toArray());
        return out;
    }

    @Override
    public void save(String zh, String en, String kind) {
        jdbc.update("""
                INSERT INTO feed_content_variants
                    (source_kind, source_key, locale, variant_kind, variant_text,
                     zh_hash, zh, kind, en, failures, updated_at)
                VALUES ('text', ?, 'en', 'english_copy', ?, ?, ?, ?, ?, 0, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE en=VALUES(en), failures=0, updated_at=UTC_TIMESTAMP(3),
                    variant_text=VALUES(variant_text)
                """, hash(zh), en, hash(zh), zh, kind == null ? "text" : kind, en);
    }

    @Override
    public void recordFailure(String zh, String kind) {
        jdbc.update("""
                INSERT INTO feed_content_variants
                    (source_kind, source_key, locale, variant_kind, zh_hash, zh, kind, failures, updated_at)
                VALUES ('text', ?, 'en', 'english_copy', ?, ?, ?, 1, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE failures=failures+1, updated_at=UTC_TIMESTAMP(3)
                """, hash(zh), hash(zh), zh, kind == null ? "text" : kind);
    }

    @Override
    public List<Untranslated> listUntranslatedPublicTexts(int limit) {
        return jdbc.query("""
                SELECT DISTINCT t.zh, t.kind FROM (
                  SELECT title AS zh, 'headline' AS kind FROM feed_publications
                  WHERE selected = 1 AND visibility = 'public' AND title <> ''
                  UNION
                  SELECT summary AS zh, 'text' AS kind FROM feed_publications
                  WHERE selected = 1 AND visibility = 'public'
                    AND summary IS NOT NULL AND summary <> ''
                  UNION
                  SELECT reason AS zh, 'text' AS kind FROM feed_publications
                  WHERE selected = 1 AND visibility = 'public'
                    AND reason IS NOT NULL AND reason <> ''
                ) t
                WHERE NOT EXISTS (SELECT 1 FROM feed_content_variants c
                                  WHERE c.zh = t.zh AND c.en IS NOT NULL)
                  AND NOT EXISTS (SELECT 1 FROM feed_content_variants c
                                  WHERE c.zh = t.zh AND c.failures >= 3)
                ORDER BY t.kind, t.zh
                LIMIT ?
                """, (rs, rowNum) -> new Untranslated(rs.getString("zh"),
                rs.getString("kind")), limit);
    }

    private static String hash(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
