-- 034 收尾：确为 UUID 的 ID 列 VARCHAR(128) 收缩为 CHAR(36)。
-- 生成侧核实：claim/entry/search_document 为 deterministicId=nameUUIDFromBytes（36 字符），
-- embedding/search_document 默认 UUID()，compaction/summary/deadline 为 randomUUID，
-- runtime_messages.message_id 为 nameUUID 派生，引用列（context_items/runtime_state/events）同源。
-- 未核实为 UUID 的引用列不动（attachments.message_id 实为 request_id 锚、外部消息 ID 等）。
-- 逐列守卫：存量最大长度 >36 时跳过并告警，人工核对后重跑。幂等，可重复执行。

DROP PROCEDURE IF EXISTS cute_id_char36;
DELIMITER $$
CREATE PROCEDURE cute_id_char36()
BEGIN
    DECLARE max_len BIGINT;
    DECLARE col_type VARCHAR(64);
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_claims' AND column_name = 'claim_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`claim_id`)), 0) INTO max_len FROM `memory_claims`;
        IF max_len <= 36 THEN
            ALTER TABLE `memory_claims` MODIFY `claim_id` CHAR(36) NOT NULL COMMENT 'UUID 或导入确定性 ID（nameUUID）';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): memory_claims.claim_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_claims' AND column_name = 'supersedes_claim_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`supersedes_claim_id`)), 0) INTO max_len FROM `memory_claims`;
        IF max_len <= 36 THEN
            ALTER TABLE `memory_claims` MODIFY `supersedes_claim_id` CHAR(36) NULL COMMENT '取代链';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): memory_claims.supersedes_claim_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_entries' AND column_name = 'entry_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`entry_id`)), 0) INTO max_len FROM `memory_entries`;
        IF max_len <= 36 THEN
            ALTER TABLE `memory_entries` MODIFY `entry_id` CHAR(36) NOT NULL COMMENT 'UUID';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): memory_entries.entry_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'embedding_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`embedding_id`)), 0) INTO max_len FROM `memory_embeddings`;
        IF max_len <= 36 THEN
            ALTER TABLE `memory_embeddings` MODIFY `embedding_id` CHAR(36) NOT NULL DEFAULT (UUID());
        ELSE
            SELECT CONCAT('SKIP CHAR(36): memory_embeddings.embedding_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'entry_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`entry_id`)), 0) INTO max_len FROM `memory_embeddings`;
        IF max_len <= 36 THEN
            ALTER TABLE `memory_embeddings` MODIFY `entry_id` CHAR(36) NULL;
        ELSE
            SELECT CONCAT('SKIP CHAR(36): memory_embeddings.entry_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND column_name = 'search_document_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`search_document_id`)), 0) INTO max_len FROM `runtime_search_documents`;
        IF max_len <= 36 THEN
            ALTER TABLE `runtime_search_documents` MODIFY `search_document_id` CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): runtime_search_documents.search_document_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND column_name = 'claim_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`claim_id`)), 0) INTO max_len FROM `runtime_search_documents`;
        IF max_len <= 36 THEN
            ALTER TABLE `runtime_search_documents` MODIFY `claim_id` CHAR(36) NULL;
        ELSE
            SELECT CONCAT('SKIP CHAR(36): runtime_search_documents.claim_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'agent_compactions' AND column_name = 'compaction_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`compaction_id`)), 0) INTO max_len FROM `agent_compactions`;
        IF max_len <= 36 THEN
            ALTER TABLE `agent_compactions` MODIFY `compaction_id` CHAR(36) NOT NULL COMMENT 'UUID';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): agent_compactions.compaction_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'agent_compactions' AND column_name = 'previous_compaction_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`previous_compaction_id`)), 0) INTO max_len FROM `agent_compactions`;
        IF max_len <= 36 THEN
            ALTER TABLE `agent_compactions` MODIFY `previous_compaction_id` CHAR(36) NULL COMMENT '上一检查点';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): agent_compactions.previous_compaction_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_summaries' AND column_name = 'summary_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`summary_id`)), 0) INTO max_len FROM `runtime_summaries`;
        IF max_len <= 36 THEN
            ALTER TABLE `runtime_summaries` MODIFY `summary_id` CHAR(36) NOT NULL COMMENT 'UUID';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): runtime_summaries.summary_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'agent_session_memory_capture_deadlines' AND column_name = 'deadline_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`deadline_id`)), 0) INTO max_len FROM `agent_session_memory_capture_deadlines`;
        IF max_len <= 36 THEN
            ALTER TABLE `agent_session_memory_capture_deadlines` MODIFY `deadline_id` CHAR(36) NOT NULL COMMENT 'UUID';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): agent_session_memory_capture_deadlines.deadline_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_messages' AND column_name = 'message_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`message_id`)), 0) INTO max_len FROM `runtime_messages`;
        IF max_len <= 36 THEN
            ALTER TABLE `runtime_messages` MODIFY `message_id` CHAR(36) NOT NULL COMMENT 'UUID（nameUUID 派生）';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): runtime_messages.message_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'agent_context_items' AND column_name = 'message_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`message_id`)), 0) INTO max_len FROM `agent_context_items`;
        IF max_len <= 36 THEN
            ALTER TABLE `agent_context_items` MODIFY `message_id` CHAR(36) NULL;
        ELSE
            SELECT CONCAT('SKIP CHAR(36): agent_context_items.message_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'agent_runtime_state' AND column_name = 'latest_user_message_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`latest_user_message_id`)), 0) INTO max_len FROM `agent_runtime_state`;
        IF max_len <= 36 THEN
            ALTER TABLE `agent_runtime_state` MODIFY `latest_user_message_id` CHAR(36) NULL COMMENT '最近用户消息';
        ELSE
            SELECT CONCAT('SKIP CHAR(36): agent_runtime_state.latest_user_message_id max length ', max_len) AS warning;
        END IF;
    END IF;
    SELECT column_type INTO col_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'message_id';
    IF col_type <> 'char(36)' THEN
        SELECT COALESCE(MAX(CHAR_LENGTH(`message_id`)), 0) INTO max_len FROM `runtime_events`;
        IF max_len <= 36 THEN
            ALTER TABLE `runtime_events` MODIFY `message_id` CHAR(36) NULL;
        ELSE
            SELECT CONCAT('SKIP CHAR(36): runtime_events.message_id max length ', max_len) AS warning;
        END IF;
    END IF;
END$$
DELIMITER ;
CALL cute_id_char36();
DROP PROCEDURE IF EXISTS cute_id_char36;
