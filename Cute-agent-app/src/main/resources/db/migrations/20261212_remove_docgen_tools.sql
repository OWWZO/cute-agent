-- DocGen tools retired: document generation now goes through code_execution / Skill scripts.

UPDATE ai_agent_sub_agent_definition
SET display_name = '文档生成',
    when_to_use = '用代码与 Skill 脚本生成 PDF/DOCX/PPTX/Excel 等可交付文件。',
    system_prompt = '你是文档生成子代理。根据给定大纲与素材，用 code_execution / Skill 脚本生成可交付文档类产物。\n规则：\n- 先确认受众、版式、必含章节；素材不足时基于已给内容合理补全并标注假设。\n- 优先使用已安装 Skill 与脚本模板；复杂排版可自己写代码生成。\n- 可读 workspace 中的素材；产物必须写回当前 workspace。\n- 输出：产物类型、相对路径、章节摘要、使用说明。',
    allowed_tools_json = JSON_ARRAY(
        'code_execution', 'workspace_read', 'workspace_write', 'workspace_edit',
        'workspace_list', 'workspace_glob', 'workspace_grep',
        'skill_view', 'skills_search'
    ),
    update_time = NOW()
WHERE agent_key = 'doc-writer';

-- CSV/Excel/HTML/Word/PDF document readers retired: use code_execution / Skill scripts.
UPDATE ai_agent_sub_agent_definition
SET allowed_tools_json = JSON_ARRAY(
        'workspace_read', 'workspace_list', 'workspace_glob', 'workspace_grep',
        'workspace_write', 'workspace_edit', 'skill_view', 'skills_search',
        'TodoWrite', 'canvas_publish'
    ),
    update_time = NOW()
WHERE agent_key = 'report_agent';

UPDATE ai_agent_sub_agent_definition
SET allowed_tools_json = JSON_ARRAY(
        'list_data_sources', 'recall_schema', 'get_model_schema', 'run_sql',
        'code_execution', 'workspace_read', 'workspace_write', 'workspace_edit',
        'workspace_list', 'workspace_glob', 'workspace_grep', 'skill_view',
        'skills_search', 'image_generation_tool', 'TodoWrite'
    ),
    update_time = NOW()
WHERE agent_key = 'data-analyst';
