-- 轮次来源类型化：区分用户输入与后台任务完成结果。
-- 两列均可空，不回填历史；旧数据读取侧只做最小归一化。
ALTER TABLE ai_agent_dialogue_run
    ADD COLUMN turn_origin VARCHAR(32) NULL
        COMMENT '轮次产品语义来源：userInput / backgroundResult' AFTER trigger_source,
    ADD COLUMN turn_origin_meta_json JSON NULL
        COMMENT '后台结果轮的有界来源元数据' AFTER turn_origin;

ALTER TABLE ai_agent_dialogue_run
    ADD KEY idx_dialogue_run_turn_origin (session_id, deleted, turn_origin);
