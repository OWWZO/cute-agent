package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface HotspotPublicationMapper extends BaseMapper<HotspotPublicationPO> {

    @Select("SELECT * FROM hotspot_publication WHERE article_id = #{articleId} FOR UPDATE")
    HotspotPublicationPO selectForUpdate(@Param("articleId") String articleId);

    @Select("SELECT id FROM hotspot_fact WHERE id = #{factId} FOR UPDATE")
    Long lockFact(@Param("factId") long factId);

    @Select("SELECT scope FROM runtime_derived_versions WHERE scope = 'report_candidates' FOR SHARE")
    String lockReportCandidatesShared();

    @Select("""
            SELECT fa.fact_id AS factId, f.story_id AS storyId
            FROM hotspot_fact_article fa
            JOIN hotspot_fact f ON f.id = fa.fact_id
            LEFT JOIN hotspot_story s ON s.id = f.story_id
            WHERE fa.article_id = #{articleId}
              AND fa.role IN ('primary', 'report')
              AND (s.id IS NULL OR s.merged_into IS NULL)
              AND NOT EXISTS (
                  SELECT 1 FROM hotspot_analysis a
                  WHERE a.article_id = fa.article_id
                    AND JSON_UNQUOTE(JSON_EXTRACT(a.output, '$.scope')) = 'composite'
                    AND a.id = (SELECT a2.id FROM hotspot_analysis a2
                                WHERE a2.article_id = fa.article_id
                                ORDER BY a2.input_revision DESC, a2.id DESC LIMIT 1)
              )
            ORDER BY (fa.role = 'primary') DESC, fa.created_at ASC
            LIMIT 1
            """)
    Map<String, Object> selectMembership(@Param("articleId") String articleId);

    @Select("""
            SELECT p.article_id AS articleId, p.source_id AS sourceId, p.body_mode AS bodyMode,
                   p.score AS score, p.timeline_at AS timelineAt, p.seat AS seat,
                   (p.selected = 1 AND p.visibility = 'public' AND EXISTS (
                       SELECT 1 FROM hotspot_fact_article fa
                       WHERE fa.fact_id = p.fact_id AND fa.article_id = p.article_id
                         AND fa.role IN ('primary', 'report')
                         AND NOT EXISTS (
                             SELECT 1 FROM hotspot_analysis a
                             WHERE a.article_id = p.article_id
                               AND JSON_UNQUOTE(JSON_EXTRACT(a.output, '$.scope')) = 'composite'
                               AND a.id = (SELECT a2.id FROM hotspot_analysis a2
                                           WHERE a2.article_id = p.article_id
                                           ORDER BY a2.input_revision DESC, a2.id DESC LIMIT 1)
                         )
                   )) AS holds,
                   s.tier AS sourceTier,
                   JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.publisherRole')) AS publisherRole,
                   s.owner_entity_id AS ownerEntityId,
                   f.subject AS factSubject
            FROM hotspot_publication p
            JOIN hotspot_source s ON s.id = p.source_id
            JOIN hotspot_fact f ON f.id = p.fact_id
            WHERE p.fact_id = #{factId}
            """)
    List<Map<String, Object>> selectSeatMembers(@Param("factId") long factId);

    @Update("UPDATE hotspot_publication SET seat = #{seat}, updated_at = NOW(3) WHERE article_id = #{articleId}")
    int updateSeat(@Param("articleId") String articleId, @Param("seat") boolean seat);

    @Update("""
            UPDATE hotspot_article SET grouping_status = 'complete',
                grouped_at = COALESCE(grouped_at, #{groupedAt})
            WHERE id = #{articleId}
            """)
    int markGroupingComplete(@Param("articleId") String articleId,
                             @Param("groupedAt") LocalDateTime groupedAt);

    @Select("SELECT COUNT(1) FROM hotspot_selected_state WHERE article_id = #{articleId}")
    long countSelectedState(@Param("articleId") String articleId);

    @Select("""
            SELECT MIN(timeline_at) FROM hotspot_publication
            WHERE fact_id = #{factId} AND eligible = 1 AND visibility = 'public'
              AND article_id <> #{excludeArticleId}
            """)
    LocalDateTime selectMinFoldableTimeline(@Param("factId") long factId,
                                            @Param("excludeArticleId") String excludeArticleId);

    @Select("""
            SELECT changed_at FROM hotspot_selected_ledger
            WHERE article_id = #{articleId} AND op = 'upsert'
            ORDER BY seq ASC LIMIT 1
            """)
    LocalDateTime selectFirstSelectedUpsertAt(@Param("articleId") String articleId);

    @Select("""
            SELECT COUNT(1) FROM hotspot_report r
            WHERE r.kind = 'daily'
              AND r.`key` IN (#{day}, #{nextDay})
              AND r.window_start <= #{effectiveAt} AND r.window_end > #{effectiveAt}
              AND NOT (
                  JSON_CONTAINS(r.content, JSON_OBJECT(
                      'sections', JSON_ARRAY(JSON_OBJECT(
                          'items', JSON_ARRAY(JSON_OBJECT('itemId', #{articleId}))))))
                  OR JSON_CONTAINS(r.content, JSON_OBJECT(
                      'sections', JSON_ARRAY(JSON_OBJECT(
                          'items', JSON_ARRAY(JSON_OBJECT(
                              'related', JSON_ARRAY(JSON_OBJECT('itemId', #{articleId}))))))))
                  OR JSON_CONTAINS(r.content, JSON_OBJECT(
                      'flashes', JSON_ARRAY(JSON_OBJECT('itemId', #{articleId}))))
              )
            """)
    long countDailyReportsMissingArticle(@Param("articleId") String articleId,
                                         @Param("day") String day,
                                         @Param("nextDay") String nextDay,
                                         @Param("effectiveAt") LocalDateTime effectiveAt);
}
