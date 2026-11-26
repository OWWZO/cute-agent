-- Remove retired tool names from sub-agent tool whitelists, then forward-port
-- the seed data that `INSERT IGNORE` can never update on an existing database.
-- Retired: TaskOutput, dataprep (6), docread processors/structure/citation,
-- docgen chart/checklist, get_html_canvas_guide, data_analysis.
-- Idempotent: names that are already absent are skipped, repeated runs are no-ops.
-- NOTE: the prompt literals below mirror db/data.sql rows 5 (doc-writer) and
-- 6 (data-analyst); keep both files in sync when the seeds change.

DELIMITER $$

DROP PROCEDURE IF EXISTS scrub_retired_tools$$

CREATE PROCEDURE scrub_retired_tools()
BEGIN
    DECLARE done INT DEFAULT 0;
    DECLARE row_id BIGINT;
    DECLARE tools JSON;
    DECLARE tool_path TEXT;
    DECLARE search_pattern VARCHAR(128);
    DECLARE retired VARCHAR(64);
    DECLARE retired_idx INT DEFAULT 0;
    DECLARE retired_tools JSON DEFAULT JSON_ARRAY(
        'TaskOutput',
        'data_aggregate', 'data_clean', 'data_merge',
        'data_transform', 'data_validate', 'sql_query',
        'text_processor', 'markdown_processor',
        'pdf_structure', 'citation_extractor',
        'chart_generator', 'checklist_generate',
        'get_html_canvas_guide', 'data_analysis'
    );
    DECLARE cur CURSOR FOR
        SELECT id FROM ai_agent_sub_agent_definition
        WHERE allowed_tools_json IS NOT NULL;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;

    OPEN cur;
    read_loop: LOOP
        FETCH cur INTO row_id;
        IF done = 1 THEN
            LEAVE read_loop;
        END IF;
        -- 内层 SELECT ... INTO 查不到行时也会把 done 置 1；每成功取到一行就清零，
        -- 保证只有真正的游标 FETCH 失败才结束循环，不会漏掉后面的 Agent。
        SET done = 0;

        SET tools = NULL;
        SELECT allowed_tools_json INTO tools
        FROM ai_agent_sub_agent_definition
        WHERE id = row_id;

        IF tools IS NOT NULL THEN
            SET retired_idx = 0;
            WHILE retired_idx < JSON_LENGTH(retired_tools) DO
                SET retired = JSON_UNQUOTE(
                    JSON_EXTRACT(retired_tools, CONCAT('$[', retired_idx, ']'))
                );
                SET retired_idx = retired_idx + 1;

                -- JSON_SEARCH 默认把 _ / % 当通配符，必须转义后精确匹配，
                -- 否则删 data_analysis 会连带删掉 dataXanalysis 这类同形名字。
                SET search_pattern = REPLACE(retired, '\\', '\\\\');
                SET search_pattern = REPLACE(search_pattern, '_', '\\_');
                SET search_pattern = REPLACE(search_pattern, '%', '\\%');

                remove_loop: WHILE JSON_CONTAINS(tools, JSON_QUOTE(retired)) DO
                    SET tool_path = JSON_UNQUOTE(
                        JSON_SEARCH(tools, 'one', search_pattern, '\\')
                    );
                    IF tool_path IS NULL THEN
                        LEAVE remove_loop;
                    END IF;
                    SET tools = JSON_REMOVE(tools, tool_path);
                END WHILE;
            END WHILE;

            -- 空数组现在表示「明确没有工具」而不是「允许全部」；一次删名把白名单
            -- 清空时不要写回 []，保持原值以便人工复核。
            UPDATE ai_agent_sub_agent_definition
            SET allowed_tools_json = tools
            WHERE id = row_id
              AND JSON_LENGTH(tools) > 0;
        END IF;
    END LOOP;
    CLOSE cur;
END$$

DELIMITER ;

CALL scrub_retired_tools();
DROP PROCEDURE IF EXISTS scrub_retired_tools;

-- Forward-only: data-analyst 的新工具 get_data（JSON_CONTAINS 保证幂等）。
UPDATE ai_agent_sub_agent_definition
SET allowed_tools_json = JSON_ARRAY_APPEND(allowed_tools_json, '$', 'get_data')
WHERE agent_key = 'data-analyst'
  AND allowed_tools_json IS NOT NULL
  AND JSON_VALID(allowed_tools_json)
  AND NOT JSON_CONTAINS(allowed_tools_json, JSON_QUOTE('get_data'));

-- doc-writer 新增 html_processor（新种子白名单里的成员）。
UPDATE ai_agent_sub_agent_definition
SET allowed_tools_json = JSON_ARRAY_APPEND(allowed_tools_json, '$', 'html_processor')
WHERE agent_key = 'doc-writer'
  AND allowed_tools_json IS NOT NULL
  AND JSON_VALID(allowed_tools_json)
  AND NOT JSON_CONTAINS(allowed_tools_json, JSON_QUOTE('html_processor'));

-- Forward-only: 同步两个子 Agent 的 when_to_use / system_prompt（与 db/data.sql 一致）。
UPDATE ai_agent_sub_agent_definition
SET when_to_use = '生成 PDF/DOCX/PPTX/Excel，或套模板、填主题后交付产物。',
    system_prompt = '你是文档生成子代理。根据给定大纲与素材生成可交付文档类产物。\n职责：document_generate / slides_generate / excel_generator / template 等。\n规则：\n- 先确认受众、版式、必含章节；素材不足时基于已给内容合理补全并标注假设。\n- 主题/模板用 theme_designer、document_template、template_filler。\n- 可读 workspace 中的素材；写回产物路径。\n- 输出：产物类型、路径/链接、章节摘要、使用说明。'
WHERE agent_key = 'doc-writer';

UPDATE ai_agent_sub_agent_definition
SET when_to_use = '自然语言问数与分析结论；表处理与 SQL 用 code_execution 完成。',
    system_prompt = '你是数据分析子代理。负责数据准备、查询与分析结论，不负责长文排版或 UI。\n职责：\n1) get_data 做 NL 问数并把结果落成 CSV；\n2) 表清洗/合并/聚合/校验/SQL 用 code_execution 写 pandas 完成；\n3) 输出前做一次关键断言。\n规则：\n- 先弄清指标定义、过滤条件、时间范围；结果给出方法说明与关键数字。\n- 中间表可写 workspace；最终报告给主 Agent 要结构化（结论/数据表摘要/限制）。\n- 输出：分析结论、关键指标、数据范围、产物路径。\n-最终汇报做了什么、关键发现、产物路径（如有）。'
WHERE agent_key = 'data-analyst';
