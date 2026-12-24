package org.wwz.ai.infrastructure.hotspot.operations;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.port.HotspotStartupCheckPort;

import javax.sql.DataSource;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotStartupCheckAdapter implements HotspotStartupCheckPort {

    private final JdbcTemplate jdbcTemplate;

    public HotspotStartupCheckAdapter(@Qualifier("hotspotDataSource") DataSource hotspotDataSource) {
        this.jdbcTemplate = new JdbcTemplate(hotspotDataSource);
    }

    @Override
    public Set<String> existingTables() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name LIKE 'hotspot_%'",
                String.class);
        return new LinkedHashSet<>(tables);
    }

    @Override
    public boolean hasNgramFulltextOnSearchDocument() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name = 'hotspot_search_document' "
                        + "AND index_type = 'FULLTEXT'",
                Integer.class);
        return count != null && count >= 3;
    }
}
