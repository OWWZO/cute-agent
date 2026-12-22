-- 本轮 workspace_read 图片读取的模型能力门控：默认保守为 0，不按模型名猜测。
ALTER TABLE ai_client_model
    ADD COLUMN supports_image TINYINT NOT NULL DEFAULT 0 COMMENT 'support image input' AFTER supports_thinking;
