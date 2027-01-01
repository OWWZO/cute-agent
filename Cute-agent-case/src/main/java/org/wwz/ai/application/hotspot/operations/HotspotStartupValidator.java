package org.wwz.ai.application.hotspot.operations;

import org.wwz.ai.domain.hotspot.operations.port.HotspotStartupCheckPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 启动门禁：缺表、缺 ngram 全文索引、worker 配置非法或公开读路径引入模型依赖时阻止启动。
 */
public class HotspotStartupValidator {

    public static final Set<String> REQUIRED_TABLES = Set.of(
            "ingest_sources", "scheduler_jobs", "scheduler_job_runs",
            "feed_articles", "feed_article_revisions", "ingest_discoveries",
            "feed_content_variants",
            "feed_analyses", "feed_editorial_overrides", "feed_publications",
            "feed_selection_events", "feed_surface_state",
            "feed_grouping_decisions", "feed_grouping_overrides",
            "feed_facts", "feed_fact_articles", "feed_stories", "feed_story_aliases",
            "feed_story_links", "feed_story_digests", "feed_story_signals",
            "feed_rankings", "feed_story_heat_hourly",
            "feed_reports", "feed_report_revisions",
            "runtime_work_items", "runtime_outbox", "runtime_events", "runtime_llm_calls",
            "runtime_search_documents", "memory_embeddings", "memory_embedding_models",
            "runtime_derived_versions", "user_preferences", "feed_budgets",
            "feed_interactions", "feed_interaction_restrictions",
            "scheduler_delivery_targets", "scheduler_terminal_signals",
            "ingest_events", "eval_runs", "eval_results",
            "feed_media_state", "media_items", "feed_units",
            "feed_prompts", "feed_runs", "feed_run_steps");

    private final HotspotStartupCheckPort checkPort;
    private final HotspotProperties properties;

    public HotspotStartupValidator(HotspotStartupCheckPort checkPort, HotspotProperties properties) {
        this.checkPort = checkPort;
        this.properties = properties;
    }

    public void validate() {
        validateTables();
        validateNgramFulltext();
        validateWorkerConfig();
        validatePublicReadPath();
    }

    private void validateTables() {
        Set<String> existing = new LinkedHashSet<>(checkPort.existingTables());
        List<String> missing = new ArrayList<>();
        for (String table : REQUIRED_TABLES) {
            if (!existing.contains(table)) {
                missing.add(table);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("hotspot migrations are incomplete; missing tables: " + missing);
        }
    }

    private void validateNgramFulltext() {
        if (!checkPort.hasNgramFulltextOnSearchDocument()) {
            throw new IllegalStateException(
                    "runtime_search_documents must have FULLTEXT ngram indexes before startup");
        }
    }

    private void validateWorkerConfig() {
        if (properties.getDatasource().getUrl() == null || properties.getDatasource().getUrl().isBlank()) {
            throw new IllegalStateException("hotspot.datasource.url is required");
        }
        if (properties.getWorker().getLeaseSeconds() <= 0
                || properties.getWorker().getPollIntervalMs() <= 0
                || properties.getWorker().getBatchSize() <= 0) {
            throw new IllegalStateException("hotspot.worker lease/poll/batch settings must be positive");
        }
    }

    private void validatePublicReadPath() {
        try {
            Class<?> service = Class.forName(
                    "org.wwz.ai.application.hotspot.publication.HotspotPublicationService");
            for (Field field : service.getDeclaredFields()) {
                String name = field.getName().toLowerCase();
                String type = field.getType().getName().toLowerCase();
                if (name.contains("model") || name.contains("embedding") || name.contains("llm")
                        || type.contains("modelgateway") || type.contains("embeddinggateway")) {
                    throw new IllegalStateException(
                            "public read path must not depend on model/embedding gateway: " + field.getName());
                }
            }
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("public read path service is missing", e);
        }
    }
}
