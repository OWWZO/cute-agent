-- 修正 20261214 迁移的历史误判：当时把「非空标题」一律标成 first_input，
-- 其中包含用户手动改过的名字，导致 AI 生成标题能覆盖用户标题。
--
-- 判定：first_input 的标题应当等于「首轮非空 query 的前 30 个字符」。
-- 不一致说明用户改过，回填 custom；一致则保留 first_input。
-- 可重复执行：只处理仍为 first_input 的行。

UPDATE ai_agent_dialogue_session s
SET s.title_source = 'custom',
    s.update_time = NOW()
WHERE s.deleted = 0
  AND s.title_source = 'first_input'
  AND s.title IS NOT NULL
  AND TRIM(s.title) <> ''
  AND TRIM(s.title) <> '新对话'
  AND TRIM(s.title) <> LEFT(TRIM((
        SELECT r.query_text
        FROM ai_agent_dialogue_run r
        WHERE r.session_id = s.session_id
          AND r.deleted = 0
          AND r.query_text IS NOT NULL
          AND TRIM(r.query_text) <> ''
        ORDER BY r.create_time ASC, r.id ASC
        LIMIT 1
  )), 30);
