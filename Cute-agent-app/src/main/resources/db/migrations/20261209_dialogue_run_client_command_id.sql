-- Phase 4: 客户端命令幂等键。
-- 同一会话内同一个 commandId 只允许对应一个 run；NUll（旧客户端）不参与唯一约束。
ALTER TABLE ai_agent_dialogue_run
    ADD COLUMN client_command_id VARCHAR(64) NULL COMMENT '客户端幂等命令ID；同会话唯一' AFTER turn_id,
    ADD UNIQUE KEY uk_dialogue_session_command (session_id, client_command_id);
