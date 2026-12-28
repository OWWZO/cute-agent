-- canvas_publish retired from the model tool table: implementation and
-- replay projection stay for historical sessions, but no agent may call it.
-- Remove it from every sub-agent definition that still allows it
-- (report_agent seed included); JSON_REMOVE needs the element index, so
-- rebuild the array without the retired name.
UPDATE ai_agent_sub_agent_definition
SET allowed_tools_json = (
        SELECT JSON_ARRAYAGG(tool_name)
        FROM JSON_TABLE(
            ai_agent_sub_agent_definition.allowed_tools_json,
            '$[*]' COLUMNS (tool_name VARCHAR(128) PATH '$')
        ) AS tools
        WHERE tool_name <> 'canvas_publish'
    ),
    update_time = NOW()
WHERE JSON_CONTAINS(allowed_tools_json, JSON_QUOTE('canvas_publish'));
