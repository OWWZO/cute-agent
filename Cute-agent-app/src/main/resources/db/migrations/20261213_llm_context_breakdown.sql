-- 上下文分项估算：只服务 ContextMeter 展示，不参与压缩/工具预算。
ALTER TABLE ai_agent_llm_invocation
    ADD COLUMN context_breakdown_json JSON NULL
    COMMENT '上下文分项估算（JSON 数组，展示专用）'
    AFTER est_tool_tokens;
