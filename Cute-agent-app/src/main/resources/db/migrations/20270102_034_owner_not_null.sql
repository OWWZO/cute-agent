-- 034 收尾：owner_user_id 可收紧子集改 NOT NULL。
-- 写入方已补齐：tool/llm 调用与 token usage 插入时由 run 派生，reasoning 由 llm_call 派生，
-- todo 快照/重启检查点/mailbox 插入时由 session 派生，其余表原本即填 owner。
-- agent_message_mailbox 只回填不收紧：未绑定渠道的系统/外部唤醒行归属为空是定义内行为。
-- runtime_llm_calls 只回填不收紧：热点付费回执行（logical_key 非空）owner 为空为系统。
-- sessions/agent_agents 保留可空（渠道未绑定），读侧 fail-closed 已有；系统全局/匿名/系统配置表不动。
-- 先按父表回填空值，再逐表 ALTER；回填后仍有空值的表跳过 ALTER 并输出告警，
-- 人工核对归属回填后重跑本迁移即可收紧。幂等，可重复执行。

UPDATE runtime_tool_calls t JOIN runtime_work_items w ON w.legacy_id = t.run_id SET t.owner_user_id = w.owner_user_id WHERE t.owner_user_id IS NULL AND w.owner_user_id IS NOT NULL;
UPDATE runtime_tool_calls t JOIN runtime_requests r ON r.request_id = t.request_id SET t.owner_user_id = r.owner_user_id WHERE t.owner_user_id IS NULL;
UPDATE runtime_tool_calls t JOIN sessions s ON s.session_id = t.session_id SET t.owner_user_id = s.owner_user_id WHERE t.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_llm_calls l JOIN runtime_work_items w ON w.legacy_id = l.run_id SET l.owner_user_id = w.owner_user_id WHERE l.owner_user_id IS NULL AND w.owner_user_id IS NOT NULL;
UPDATE runtime_llm_calls l JOIN runtime_requests r ON r.request_id = l.request_id SET l.owner_user_id = r.owner_user_id WHERE l.owner_user_id IS NULL;
UPDATE runtime_llm_calls l JOIN sessions s ON s.session_id = l.session_id SET l.owner_user_id = s.owner_user_id WHERE l.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_resources x JOIN runtime_requests r ON r.request_id = x.request_id SET x.owner_user_id = r.owner_user_id WHERE x.owner_user_id IS NULL;
UPDATE runtime_resources x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_tool_outputs o JOIN runtime_tool_calls t ON t.legacy_id = o.tool_call_legacy_id SET o.owner_user_id = t.owner_user_id WHERE o.owner_user_id IS NULL AND t.owner_user_id IS NOT NULL;
UPDATE runtime_llm_reasoning x JOIN runtime_llm_calls l ON l.legacy_id = x.llm_call_id SET x.owner_user_id = l.owner_user_id WHERE x.owner_user_id IS NULL AND l.owner_user_id IS NOT NULL;
UPDATE agent_token_usage x JOIN runtime_work_items w ON w.legacy_id = x.run_id SET x.owner_user_id = w.owner_user_id WHERE x.owner_user_id IS NULL AND w.owner_user_id IS NOT NULL;
UPDATE agent_token_usage x JOIN runtime_llm_calls l ON l.legacy_id = x.llm_call_id SET x.owner_user_id = l.owner_user_id WHERE x.owner_user_id IS NULL AND l.owner_user_id IS NOT NULL;
UPDATE agent_token_usage x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_message_attachments x JOIN runtime_resources r ON r.legacy_id = x.resource_legacy_id SET x.owner_user_id = r.owner_user_id WHERE x.owner_user_id IS NULL AND r.owner_user_id IS NOT NULL;
UPDATE runtime_message_attachments x JOIN runtime_requests r ON r.request_id = x.request_id SET x.owner_user_id = r.owner_user_id WHERE x.owner_user_id IS NULL;
UPDATE agent_ancestors x JOIN agent_agents a ON a.agent_id = x.agent_id SET x.owner_user_id = a.owner_user_id WHERE x.owner_user_id IS NULL AND a.owner_user_id IS NOT NULL;
UPDATE agent_ancestors x JOIN agent_agents a ON a.agent_id = x.ancestor_agent_id SET x.owner_user_id = a.owner_user_id WHERE x.owner_user_id IS NULL AND a.owner_user_id IS NOT NULL;
UPDATE agent_subagent_spawns x JOIN sessions s ON s.session_id = x.parent_session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE agent_subagent_spawns x JOIN runtime_requests r ON r.request_id = x.parent_request_id SET x.owner_user_id = r.owner_user_id WHERE x.owner_user_id IS NULL;
UPDATE agent_subagent_progress x JOIN sessions s ON s.session_id = x.parent_session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE agent_subagent_progress x JOIN sessions s ON s.session_id = x.child_session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_agent_todo_snapshots x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_interactions x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_interactions x JOIN runtime_requests r ON r.request_id = x.request_id SET x.owner_user_id = r.owner_user_id WHERE x.owner_user_id IS NULL;
UPDATE agent_capabilities x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE agent_capabilities x JOIN agent_agents a ON a.agent_id = x.agent_id SET x.owner_user_id = a.owner_user_id WHERE x.owner_user_id IS NULL AND a.owner_user_id IS NOT NULL;
UPDATE agent_volatile_context_pins x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE agent_volatile_context_pins x JOIN agent_agents a ON a.agent_id = x.agent_id SET x.owner_user_id = a.owner_user_id WHERE x.owner_user_id IS NULL AND a.owner_user_id IS NOT NULL;
UPDATE agent_recovery_owners x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE agent_recovery_owners x JOIN agent_agents a ON a.agent_id = x.agent_id SET x.owner_user_id = a.owner_user_id WHERE x.owner_user_id IS NULL AND a.owner_user_id IS NOT NULL;
UPDATE agent_restart_checkpoints x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_tool_output_payloads x JOIN runtime_requests r ON r.request_id = x.request_id SET x.owner_user_id = r.owner_user_id WHERE x.owner_user_id IS NULL;
UPDATE runtime_tool_output_payloads x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE runtime_tool_output_payloads x JOIN runtime_tool_calls t ON t.legacy_id = x.tool_invocation_id SET x.owner_user_id = t.owner_user_id WHERE x.owner_user_id IS NULL AND t.owner_user_id IS NOT NULL;
UPDATE chat_event_transports x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
UPDATE agent_message_mailbox x JOIN sessions s ON s.session_id = x.session_id SET x.owner_user_id = s.owner_user_id WHERE x.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;
-- 示例数据集种子行（data.sql）为系统行，无用户归属，统一回填 system 哨兵。
UPDATE runtime_resources SET owner_user_id = 'system' WHERE owner_user_id IS NULL AND purpose = 'example_dataset';

DROP PROCEDURE IF EXISTS cute_owner_not_null;
DELIMITER $$
CREATE PROCEDURE cute_owner_not_null()
BEGIN
    DECLARE tbl VARCHAR(128);
    DECLARE null_cnt BIGINT;
    DECLARE is_null VARCHAR(3);
    SET tbl = 'runtime_tool_calls';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_tool_calls` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_tool_calls` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_tool_outputs';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_tool_outputs` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_tool_outputs` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_ancestors';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_ancestors` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_ancestors` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_subagent_spawns';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_subagent_spawns` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_subagent_spawns` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_subagent_progress';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_subagent_progress` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_subagent_progress` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_agent_todo_snapshots';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_agent_todo_snapshots` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_agent_todo_snapshots` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_interactions';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_interactions` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_interactions` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_capabilities';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_capabilities` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_capabilities` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_volatile_context_pins';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_volatile_context_pins` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_volatile_context_pins` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_recovery_owners';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_recovery_owners` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_recovery_owners` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_restart_checkpoints';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_restart_checkpoints` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_restart_checkpoints` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_tool_output_payloads';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_tool_output_payloads` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_tool_output_payloads` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'chat_event_transports';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `chat_event_transports` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `chat_event_transports` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_llm_reasoning';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_llm_reasoning` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_llm_reasoning` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'agent_token_usage';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `agent_token_usage` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `agent_token_usage` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_resources';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_resources` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_resources` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
    SET tbl = 'runtime_message_attachments';
    SELECT is_nullable INTO is_null FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = 'owner_user_id';
    IF is_null = 'YES' THEN
        SELECT COUNT(*) INTO null_cnt FROM `runtime_message_attachments` WHERE owner_user_id IS NULL;
        IF null_cnt = 0 THEN
            ALTER TABLE `runtime_message_attachments` MODIFY owner_user_id VARCHAR(64) NOT NULL COMMENT '归属';
        ELSE
            SELECT CONCAT('SKIP owner NOT NULL: ', tbl, ' still has ', null_cnt, ' NULL owner rows') AS warning;
        END IF;
    END IF;
END$$
DELIMITER ;
CALL cute_owner_not_null();
DROP PROCEDURE IF EXISTS cute_owner_not_null;

-- mailbox owner 列注释与 schema.sql 对齐（保持可空）。
ALTER TABLE agent_message_mailbox MODIFY owner_user_id VARCHAR(64) NULL
    COMMENT '归属，插入时由 session 派生；未绑定渠道的系统/外部唤醒行可空';

-- runtime_llm_calls owner 列注释与 schema.sql 对齐（保持可空）。
ALTER TABLE runtime_llm_calls MODIFY owner_user_id VARCHAR(64) NULL
    COMMENT '归属，Agent 调用插入时由 run 派生；热点付费回执行为空为系统';
