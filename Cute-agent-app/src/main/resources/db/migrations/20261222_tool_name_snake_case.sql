-- 原生工具 canonical 名称统一为 snake_case。
-- 只迁移已知旧名；未知工具名（包括 mcp__server__tool）保持原样。
-- 幂等：重复执行是 no-op。

UPDATE ai_agent_tool_invocation
SET tool_name = CASE tool_name
    WHEN 'Agent' THEN 'agent'
    WHEN 'AgentList' THEN 'agent_list'
    WHEN 'TaskStop' THEN 'task_stop'
    WHEN 'SendMessage' THEN 'send_message'
    WHEN 'TodoWrite' THEN 'todo_write'
    WHEN 'EnterPlanMode' THEN 'enter_plan_mode'
    WHEN 'ExitPlanMode' THEN 'exit_plan_mode'
    WHEN 'AskUserQuestion' THEN 'ask_user_question'
    WHEN 'RequestDesktopControl' THEN 'request_desktop_control'
    WHEN 'WebSearch' THEN 'web_search'
    WHEN 'WebFetch' THEN 'web_fetch'
    WHEN 'ToolSearch' THEN 'tool_search'
    WHEN 'ToolDescribe' THEN 'tool_describe'
    WHEN 'ToolCall' THEN 'tool_call'
    WHEN 'ListMcpResources' THEN 'list_mcp_resources'
    WHEN 'ListMcpResourceTemplates' THEN 'list_mcp_resource_templates'
    WHEN 'ReadMcpResource' THEN 'read_mcp_resource'
    WHEN 'image_generation_tool' THEN 'image_generation'
    WHEN 'multimodalagent_tool' THEN 'multimodal_agent'
    ELSE tool_name
END
WHERE tool_name IN (
    'Agent', 'AgentList', 'TaskStop', 'SendMessage', 'TodoWrite',
    'EnterPlanMode', 'ExitPlanMode', 'AskUserQuestion', 'RequestDesktopControl',
    'WebSearch', 'WebFetch', 'ToolSearch', 'ToolDescribe', 'ToolCall',
    'ListMcpResources', 'ListMcpResourceTemplates', 'ReadMcpResource',
    'image_generation_tool', 'multimodalagent_tool'
);

DELIMITER $$

DROP PROCEDURE IF EXISTS migrate_sub_agent_tool_names$$

CREATE PROCEDURE migrate_sub_agent_tool_names()
BEGIN
    DECLARE done INT DEFAULT 0;
    DECLARE row_id BIGINT;
    DECLARE allowed_tools JSON;
    DECLARE disallowed_tools JSON;
    DECLARE deferred_tools JSON;
    DECLARE old_allowed JSON;
    DECLARE old_disallowed JSON;
    DECLARE old_deferred JSON;
    DECLARE mapping_idx INT DEFAULT 0;
    DECLARE old_name VARCHAR(64);
    DECLARE new_name VARCHAR(64);
    DECLARE search_pattern VARCHAR(128);
    DECLARE tool_path TEXT;
    DECLARE old_names JSON DEFAULT JSON_ARRAY(
        'Agent', 'AgentList', 'TaskStop', 'SendMessage', 'TodoWrite',
        'EnterPlanMode', 'ExitPlanMode', 'AskUserQuestion', 'RequestDesktopControl',
        'WebSearch', 'WebFetch', 'ToolSearch', 'ToolDescribe', 'ToolCall',
        'ListMcpResources', 'ListMcpResourceTemplates', 'ReadMcpResource',
        'image_generation_tool', 'multimodalagent_tool'
    );
    DECLARE new_names JSON DEFAULT JSON_ARRAY(
        'agent', 'agent_list', 'task_stop', 'send_message', 'todo_write',
        'enter_plan_mode', 'exit_plan_mode', 'ask_user_question', 'request_desktop_control',
        'web_search', 'web_fetch', 'tool_search', 'tool_describe', 'tool_call',
        'list_mcp_resources', 'list_mcp_resource_templates', 'read_mcp_resource',
        'image_generation', 'multimodal_agent'
    );
    DECLARE mapping_count INT DEFAULT JSON_LENGTH(old_names);
    DECLARE cur CURSOR FOR
        SELECT id, allowed_tools_json, disallowed_tools_json, deferred_tools_json
        FROM ai_agent_sub_agent_definition
        WHERE allowed_tools_json IS NOT NULL
           OR disallowed_tools_json IS NOT NULL
           OR deferred_tools_json IS NOT NULL;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;

    OPEN cur;
    read_loop: LOOP
        FETCH cur INTO row_id, allowed_tools, disallowed_tools, deferred_tools;
        IF done = 1 THEN
            LEAVE read_loop;
        END IF;
        SET done = 0;
        SET old_allowed = allowed_tools;
        SET old_disallowed = disallowed_tools;
        SET old_deferred = deferred_tools;
        SET mapping_idx = 0;

        WHILE mapping_idx < mapping_count DO
            SET old_name = JSON_UNQUOTE(JSON_EXTRACT(old_names, CONCAT('$[', mapping_idx, ']')));
            SET new_name = JSON_UNQUOTE(JSON_EXTRACT(new_names, CONCAT('$[', mapping_idx, ']')));
            SET mapping_idx = mapping_idx + 1;

            SET search_pattern = REPLACE(old_name, '\\', '\\\\');
            SET search_pattern = REPLACE(search_pattern, '_', '\\_');
            SET search_pattern = REPLACE(search_pattern, '%', '\\%');

            allowed_loop: WHILE allowed_tools IS NOT NULL
                    AND JSON_CONTAINS(allowed_tools, JSON_QUOTE(old_name)) DO
                SET tool_path = JSON_UNQUOTE(JSON_SEARCH(allowed_tools, 'one', search_pattern, '\\'));
                IF tool_path IS NULL THEN
                    LEAVE allowed_loop;
                END IF;
                SET allowed_tools = JSON_REPLACE(allowed_tools, tool_path, new_name);
            END WHILE;

            disallowed_loop: WHILE disallowed_tools IS NOT NULL
                    AND JSON_CONTAINS(disallowed_tools, JSON_QUOTE(old_name)) DO
                SET tool_path = JSON_UNQUOTE(JSON_SEARCH(disallowed_tools, 'one', search_pattern, '\\'));
                IF tool_path IS NULL THEN
                    LEAVE disallowed_loop;
                END IF;
                SET disallowed_tools = JSON_REPLACE(disallowed_tools, tool_path, new_name);
            END WHILE;

            deferred_loop: WHILE deferred_tools IS NOT NULL
                    AND JSON_CONTAINS(deferred_tools, JSON_QUOTE(old_name)) DO
                SET tool_path = JSON_UNQUOTE(JSON_SEARCH(deferred_tools, 'one', search_pattern, '\\'));
                IF tool_path IS NULL THEN
                    LEAVE deferred_loop;
                END IF;
                SET deferred_tools = JSON_REPLACE(deferred_tools, tool_path, new_name);
            END WHILE;
        END WHILE;

        IF NOT (allowed_tools <=> old_allowed)
                OR NOT (disallowed_tools <=> old_disallowed)
                OR NOT (deferred_tools <=> old_deferred) THEN
            UPDATE ai_agent_sub_agent_definition
            SET allowed_tools_json = allowed_tools,
                disallowed_tools_json = disallowed_tools,
                deferred_tools_json = deferred_tools,
                update_time = NOW()
            WHERE id = row_id;
        END IF;
    END LOOP;
    CLOSE cur;
END$$

DELIMITER ;

CALL migrate_sub_agent_tool_names();
DROP PROCEDURE IF EXISTS migrate_sub_agent_tool_names;
