package org.wwz.ai.infrastructure.hotspot.dao.source;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface HotspotSourceMapper extends BaseMapper<HotspotSourcePO> {

    @Select("""
            SELECT s.id, s.tier, s.participation_mode, s.kind, s.config, s.uses,
                   s.interval_minutes, s.created_at,
                   (SELECT COUNT(*) FROM hotspot_article a
                    WHERE a.source_id = s.id AND a.discovered_at > #{since7}
                      AND a.backfill = 0) AS recent7,
                   CASE WHEN s.created_at < #{since14}
                          AND NOT EXISTS (SELECT 1 FROM hotspot_article a
                                          WHERE a.source_id = s.id AND a.discovered_at > #{since14}
                                            AND a.backfill = 0)
                          AND NOT EXISTS (SELECT 1 FROM hotspot_article_discovery d
                                          JOIN hotspot_article a ON a.id = d.article_id
                                          WHERE d.source_id = s.id AND d.discovered_at > #{since14}
                                            AND a.backfill = 0)
                        THEN 1 ELSE 0 END AS dormant14,
                   CASE WHEN s.created_at < #{since30}
                          AND NOT EXISTS (SELECT 1 FROM hotspot_article a
                                          WHERE a.source_id = s.id AND a.discovered_at > #{since30}
                                            AND a.backfill = 0)
                          AND NOT EXISTS (SELECT 1 FROM hotspot_article_discovery d
                                          JOIN hotspot_article a ON a.id = d.article_id
                                          WHERE d.source_id = s.id AND d.discovered_at > #{since30}
                                            AND a.backfill = 0)
                        THEN 1 ELSE 0 END AS dormant30
            FROM hotspot_source s
            WHERE s.enabled = 1 AND s.kind IN ('rss', 'web_list', 'json_list', 'x_search')
            ORDER BY s.id
            """)
    List<Map<String, Object>> selectAdaptiveCadence(@Param("since7") LocalDateTime since7,
                                                    @Param("since14") LocalDateTime since14,
                                                    @Param("since30") LocalDateTime since30);

    @Update("""
            UPDATE hotspot_source SET interval_minutes = #{intervalMinutes},
              next_fetch_at = CASE WHEN #{intervalMinutes} < interval_minutes AND next_fetch_at IS NOT NULL
                THEN LEAST(next_fetch_at, #{pullTo}) ELSE next_fetch_at END,
              updated_at = UTC_TIMESTAMP(3)
            WHERE id = #{sourceId} AND interval_minutes <> #{intervalMinutes}
            """)
    int updateInterval(@Param("sourceId") String sourceId,
                       @Param("intervalMinutes") int intervalMinutes,
                       @Param("pullTo") LocalDateTime pullTo);
}
