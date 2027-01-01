-- spec 034 第 10 批：清理与收官
-- 92 张旧表清零核对的收口迁移：前 9 批已逐批搬数据并 DROP 大部分旧表，
-- 本迁移补齐最后一处生产引用（cute-ui 修复意图收编 runtime 域）并把全部
-- 退役表（含历史 bak 备份表）逐张 DROP IF EXISTS，作为清零清单的唯一出处：
-- LegacySchemaPurgeTest 解析本文件 DROP 清单，断言 schema.sql 无旧表建表、
-- mapper XML 无旧表引用。已有旧表的开发库手动执行本迁移；全新库走
-- schema.sql + data.sql，不要跑本迁移（INSERT ... SELECT 依赖旧表存在）。

CREATE TABLE IF NOT EXISTS runtime_cuteui_repair_intents (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    session_id    VARCHAR(128) NOT NULL COMMENT '会话ID',
    message_id    VARCHAR(128) NOT NULL COMMENT '消息身份',
    program_hash  CHAR(64)     NOT NULL COMMENT 'JS 原文 SHA-256',
    intent_index  INT          NOT NULL COMMENT '同一 key 内的应用顺序',
    search_text   MEDIUMTEXT   NOT NULL COMMENT 'SEARCH 原文片段（须唯一）',
    replace_text  MEDIUMTEXT   NULL COMMENT 'REPLACE 替换文本（空=删除）',
    model         VARCHAR(128) NULL COMMENT '产出意图的模型名',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_cuteui_replay (session_id, message_id, program_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='cute-ui JS 修复意图（重放用）';

INSERT INTO runtime_cuteui_repair_intents
    (session_id, message_id, program_hash, intent_index, search_text, replace_text, model, created_at)
SELECT session_id, message_id, program_hash, intent_index, search_text, replace_text, model, created_at
FROM ai_agent_cuteui_repair_intent;

-- 退役旧表清零（119 张：核心旧表 + 热点旧表 + 历史 bak 备份表）
DROP TABLE IF EXISTS ai_agent_artifact;
DROP TABLE IF EXISTS ai_agent_background_task;
DROP TABLE IF EXISTS ai_agent_channel_binding;
DROP TABLE IF EXISTS ai_agent_channel_identity;
DROP TABLE IF EXISTS ai_agent_conversation;
DROP TABLE IF EXISTS ai_agent_cuteui_repair_intent;
DROP TABLE IF EXISTS ai_agent_desktop_control;
DROP TABLE IF EXISTS ai_agent_dialogue_run;
DROP TABLE IF EXISTS ai_agent_dialogue_session;
DROP TABLE IF EXISTS ai_agent_display_event;
DROP TABLE IF EXISTS ai_agent_event_subscription;
DROP TABLE IF EXISTS ai_agent_external_event;
DROP TABLE IF EXISTS ai_agent_featured_conversation;
DROP TABLE IF EXISTS ai_agent_kernel_browser_session;
DROP TABLE IF EXISTS ai_agent_llm_invocation;
DROP TABLE IF EXISTS ai_agent_ltm_curated_entry;
DROP TABLE IF EXISTS ai_agent_ltm_fork_execution;
DROP TABLE IF EXISTS ai_agent_message;
DROP TABLE IF EXISTS ai_agent_message_event;
DROP TABLE IF EXISTS ai_agent_openui_repair_intent;
DROP TABLE IF EXISTS ai_agent_plan_approval;
DROP TABLE IF EXISTS ai_agent_session_capability;
DROP TABLE IF EXISTS ai_agent_session_inbox;
DROP TABLE IF EXISTS ai_agent_session_memory;
DROP TABLE IF EXISTS ai_agent_session_todo;
DROP TABLE IF EXISTS ai_agent_sub_agent_definition;
DROP TABLE IF EXISTS ai_agent_timeline_item;
DROP TABLE IF EXISTS ai_agent_tool_invocation;
DROP TABLE IF EXISTS ai_agent_tool_output_canvas_publish;
DROP TABLE IF EXISTS ai_agent_tool_output_code_interpreter;
DROP TABLE IF EXISTS ai_agent_tool_output_data_analysis;
DROP TABLE IF EXISTS ai_agent_tool_output_deep_search;
DROP TABLE IF EXISTS ai_agent_tool_output_emit_ui_patch;
DROP TABLE IF EXISTS ai_agent_tool_output_emit_ui_tree;
DROP TABLE IF EXISTS ai_agent_tool_output_image_generation;
DROP TABLE IF EXISTS ai_agent_tool_output_multimodal_agent;
DROP TABLE IF EXISTS ai_agent_transcript_block;
DROP TABLE IF EXISTS ai_agent_turn;
DROP TABLE IF EXISTS ai_agent_user_question;
DROP TABLE IF EXISTS ai_agent_visitor_identity;
DROP TABLE IF EXISTS ai_agent_working_memory_compaction;
DROP TABLE IF EXISTS ai_agent_working_memory_message;
DROP TABLE IF EXISTS ai_agent_working_memory_turn;
DROP TABLE IF EXISTS ai_client_api;
DROP TABLE IF EXISTS ai_client_model;
DROP TABLE IF EXISTS ai_client_tool_mcp;
DROP TABLE IF EXISTS chat_metric;
DROP TABLE IF EXISTS chat_model_info;
DROP TABLE IF EXISTS chat_model_relation;
DROP TABLE IF EXISTS chat_model_schema;
DROP TABLE IF EXISTS file_record;
DROP TABLE IF EXISTS sales_data;
DROP TABLE IF EXISTS session_state;
DROP TABLE IF EXISTS user_account;
DROP TABLE IF EXISTS user_auth_session;
DROP TABLE IF EXISTS hotspot_analysis;
DROP TABLE IF EXISTS hotspot_article;
DROP TABLE IF EXISTS hotspot_article_discovery;
DROP TABLE IF EXISTS hotspot_article_revision;
DROP TABLE IF EXISTS hotspot_audit_log;
DROP TABLE IF EXISTS hotspot_budget;
DROP TABLE IF EXISTS hotspot_cache_version;
DROP TABLE IF EXISTS hotspot_delivery;
DROP TABLE IF EXISTS hotspot_delivery_lease;
DROP TABLE IF EXISTS hotspot_discovery_push_state;
DROP TABLE IF EXISTS hotspot_editorial_override;
DROP TABLE IF EXISTS hotspot_embedding;
DROP TABLE IF EXISTS hotspot_english_copy;
DROP TABLE IF EXISTS hotspot_fact;
DROP TABLE IF EXISTS hotspot_fact_article;
DROP TABLE IF EXISTS hotspot_feedback;
DROP TABLE IF EXISTS hotspot_feedback_ban;
DROP TABLE IF EXISTS hotspot_feedback_submission_state;
DROP TABLE IF EXISTS hotspot_fetch_run;
DROP TABLE IF EXISTS hotspot_grouping_decision;
DROP TABLE IF EXISTS hotspot_grouping_override;
DROP TABLE IF EXISTS hotspot_hot_ranking;
DROP TABLE IF EXISTS hotspot_ingest_event;
DROP TABLE IF EXISTS hotspot_job;
DROP TABLE IF EXISTS hotspot_job_run;
DROP TABLE IF EXISTS hotspot_media_display;
DROP TABLE IF EXISTS hotspot_media_revocation;
DROP TABLE IF EXISTS hotspot_notify_target;
DROP TABLE IF EXISTS hotspot_publication;
DROP TABLE IF EXISTS hotspot_quote_translation;
DROP TABLE IF EXISTS hotspot_receipt;
DROP TABLE IF EXISTS hotspot_receipt_attempt;
DROP TABLE IF EXISTS hotspot_report;
DROP TABLE IF EXISTS hotspot_report_revision;
DROP TABLE IF EXISTS hotspot_search_document;
DROP TABLE IF EXISTS hotspot_selectbench_result;
DROP TABLE IF EXISTS hotspot_selectbench_run;
DROP TABLE IF EXISTS hotspot_selected_ledger;
DROP TABLE IF EXISTS hotspot_selected_state;
DROP TABLE IF EXISTS hotspot_setting;
DROP TABLE IF EXISTS hotspot_source;
DROP TABLE IF EXISTS hotspot_story;
DROP TABLE IF EXISTS hotspot_story_alias;
DROP TABLE IF EXISTS hotspot_story_digest;
DROP TABLE IF EXISTS hotspot_story_heat_hourly;
DROP TABLE IF EXISTS hotspot_story_link;
DROP TABLE IF EXISTS hotspot_story_signal;
DROP TABLE IF EXISTS hotspot_translation;
DROP TABLE IF EXISTS hotspot_translation_attempt;
DROP TABLE IF EXISTS ai_agent_dialogue_run_bak_20261206;
DROP TABLE IF EXISTS ai_agent_dialogue_run_bak_reassign_20261027;
DROP TABLE IF EXISTS ai_agent_dialogue_session_bak_collabmode_20261121;
DROP TABLE IF EXISTS ai_agent_dialogue_session_bak_orphan_20261027;
DROP TABLE IF EXISTS ai_agent_dialogue_session_bak_subagenttype_20261027;
DROP TABLE IF EXISTS ai_agent_llm_invocation_bak_20261206;
DROP TABLE IF EXISTS ai_agent_ltm_curated_entry_bak_ltm_20261112;
DROP TABLE IF EXISTS ai_agent_openui_repair_intent_bak_20261228;
DROP TABLE IF EXISTS ai_agent_session_todo_bak_softdel_20261123;
DROP TABLE IF EXISTS ai_agent_sub_agent_definition_bak_toolnames_20261027;
DROP TABLE IF EXISTS ai_agent_tool_invocation_bak_20261016;
DROP TABLE IF EXISTS ai_agent_tool_invocation_bak_20261206;
DROP TABLE IF EXISTS ai_agent_tool_output_emit_ui_patch_bak_20261023;
DROP TABLE IF EXISTS ai_agent_tool_output_emit_ui_tree_bak_20261023;
DROP TABLE IF EXISTS ai_agent_working_memory_turn_bak_20261027;
