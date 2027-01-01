-- 034 审计修复第 1 阶段：明文密钥清零（FR-015/FR-022，SC-006）。
-- chat_bindings.app_secret 明文列与 runtime_tool_servers.transport_config
-- 明文列改名为密文列并扩宽（aes-gcm:v1 密文比明文长）。
-- 存量明文值随列改名保留，应用在配置 CUTE_SECRET_MASTER_KEY 后
-- 首次读取即重加密回写清零（ProviderSecretCipher）；SQL 层无主密钥，
-- 不在此搬运或打印任何密钥值。未配置主密钥时应用加密 fail-closed，
-- 拒绝再写明文。runtime_providers 存量 legacy-plain 同理读取重加密。
-- 幂等：列已改名则跳过，可重复执行。

SET @has_app_secret := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'chat_bindings'
      AND column_name = 'app_secret'
);
SET @sql := IF(@has_app_secret > 0,
    'ALTER TABLE chat_bindings RENAME COLUMN app_secret TO app_secret_ciphertext',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

ALTER TABLE chat_bindings
    MODIFY COLUMN app_secret_ciphertext VARCHAR(512) NULL
        COMMENT '扩展列：bot AppSecret 密文（aes-gcm:v1，禁止打印）';

SET @has_transport_config := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_tool_servers'
      AND column_name = 'transport_config'
);
SET @sql := IF(@has_transport_config > 0,
    'ALTER TABLE runtime_tool_servers RENAME COLUMN transport_config TO transport_config_ciphertext',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

ALTER TABLE runtime_tool_servers
    MODIFY COLUMN transport_config_ciphertext TEXT NULL
        COMMENT '扩展列：传输配置密文(sse/stdio，aes-gcm:v1)';