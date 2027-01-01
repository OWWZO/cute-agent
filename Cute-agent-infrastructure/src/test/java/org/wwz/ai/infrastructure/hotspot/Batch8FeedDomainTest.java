package org.wwz.ai.infrastructure.hotspot;

import com.baomidou.mybatisplus.annotation.TableName;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisPO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleDiscoveryPO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticlePO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleRevisionPO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverridePO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotQuoteTranslationPO;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotTranslationPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotFactArticlePO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotFactPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotGroupingDecisionPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotGroupingOverridePO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotHotRankingPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotStoryAliasPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotStoryDigestPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotStoryHeatHourlyPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotStoryLinkPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotStoryPO;
import org.wwz.ai.infrastructure.hotspot.dao.event.HotspotStorySignalPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotEnglishCopyPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotIngestEventPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotMediaDisplayPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotMediaRevocationPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotSelectbenchResultPO;
import org.wwz.ai.infrastructure.hotspot.dao.operations.HotspotSelectbenchRunPO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationPO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSelectedLedgerPO;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSelectedStatePO;
import org.wwz.ai.infrastructure.hotspot.dao.report.HotspotReportPO;
import org.wwz.ai.infrastructure.hotspot.dao.report.HotspotReportRevisionPO;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourcePO;

import java.util.Map;

/** spec 034 第 8 批 T090：热点产品 PO 全部落在 feed/ingest/media/eval 分域表，无 hotspot_* 表残留。 */
public class Batch8FeedDomainTest {

    @Test
    public void productPosMapToFeedDomainTables() {
        Map<Class<?>, String> expected = Map.ofEntries(
                Map.entry(HotspotSourcePO.class, "ingest_sources"),
                Map.entry(HotspotIngestEventPO.class, "ingest_events"),
                Map.entry(HotspotArticleDiscoveryPO.class, "ingest_discoveries"),
                Map.entry(HotspotArticlePO.class, "feed_articles"),
                Map.entry(HotspotArticleRevisionPO.class, "feed_article_revisions"),
                Map.entry(HotspotStoryPO.class, "feed_stories"),
                Map.entry(HotspotStoryAliasPO.class, "feed_story_aliases"),
                Map.entry(HotspotStoryDigestPO.class, "feed_story_digests"),
                Map.entry(HotspotStoryHeatHourlyPO.class, "feed_story_heat_hourly"),
                Map.entry(HotspotStoryLinkPO.class, "feed_story_links"),
                Map.entry(HotspotStorySignalPO.class, "feed_story_signals"),
                Map.entry(HotspotFactPO.class, "feed_facts"),
                Map.entry(HotspotFactArticlePO.class, "feed_fact_articles"),
                Map.entry(HotspotAnalysisPO.class, "feed_analyses"),
                Map.entry(HotspotSelectedLedgerPO.class, "feed_selection_events"),
                Map.entry(HotspotSelectedStatePO.class, "feed_surface_state"),
                Map.entry(HotspotEditorialOverridePO.class, "feed_editorial_overrides"),
                Map.entry(HotspotGroupingDecisionPO.class, "feed_grouping_decisions"),
                Map.entry(HotspotGroupingOverridePO.class, "feed_grouping_overrides"),
                Map.entry(HotspotHotRankingPO.class, "feed_rankings"),
                Map.entry(HotspotReportPO.class, "feed_reports"),
                Map.entry(HotspotReportRevisionPO.class, "feed_report_revisions"),
                Map.entry(HotspotPublicationPO.class, "feed_publications"),
                Map.entry(HotspotTranslationPO.class, "feed_content_variants"),
                Map.entry(HotspotEnglishCopyPO.class, "feed_content_variants"),
                Map.entry(HotspotQuoteTranslationPO.class, "feed_content_variants"),
                Map.entry(HotspotMediaDisplayPO.class, "media_items"),
                Map.entry(HotspotMediaRevocationPO.class, "feed_media_state"),
                Map.entry(HotspotSelectbenchRunPO.class, "eval_runs"),
                Map.entry(HotspotSelectbenchResultPO.class, "eval_results"));
        expected.forEach((po, table) -> {
            String actual = po.getAnnotation(TableName.class).value();
            Assert.assertEquals(po.getSimpleName(), table, actual);
            Assert.assertFalse(actual.startsWith("hotspot_"));
        });
    }

    @Test
    public void mergedTablesDistinguishKinds() {
        Assert.assertEquals("translation", new HotspotTranslationPO().getVariantKind());
        Assert.assertEquals("english_copy", new HotspotEnglishCopyPO().getVariantKind());
        Assert.assertEquals("quote_translation", new HotspotQuoteTranslationPO().getVariantKind());
        HotspotSelectedStatePO selected = new HotspotSelectedStatePO();
        selected.setArticleId("a1");
        Assert.assertEquals("hotspot_selected", selected.getSurfaceKey());
        Assert.assertEquals("a1", selected.getItemKey());
    }
}
