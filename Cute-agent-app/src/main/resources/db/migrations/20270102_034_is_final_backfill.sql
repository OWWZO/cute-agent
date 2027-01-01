-- 034 审计修复：runtime_messages.is_final 存量回填。
-- 此前终态结算只写搜索 final_reply、不置位原文行，蒸馏查 is_final=1 取不到结论。
-- 回填口径与生产置位一致：每 request 最后一条可见 assistant 为最终回复
-- （窗口函数取每组最新一条，避开 MySQL UPDATE 自引用限制）。
-- 第一步按 final_reply 文档定位 request（owner_key = requestId + ':final'）；
-- 第二步兜底已完成 run（work_class='run' 且 state='completed'）的 request。
-- 幂等：已有 is_final=1 的 request 不重复置位，可重复执行。

UPDATE runtime_messages m
JOIN (
    SELECT message_id FROM (
        SELECT message_id,
               ROW_NUMBER() OVER (
                   PARTITION BY owner_user_id, session_id, request_id
                   ORDER BY created_at DESC, message_id DESC) AS rn
        FROM runtime_messages
        WHERE role = 'assistant' AND visibility = 'visible'
          AND request_id IS NOT NULL
    ) ranked WHERE rn = 1
) latest ON latest.message_id = m.message_id
JOIN runtime_search_documents d
  ON d.kind = 'final_reply'
 AND d.owner_user_id = m.owner_user_id
 AND d.session_id = m.session_id
 AND LEFT(d.owner_key, LENGTH(d.owner_key) - 6) = m.request_id
SET m.is_final = 1, m.message_kind = 'final'
WHERE m.is_final = 0
  AND NOT EXISTS (
      SELECT 1 FROM (SELECT owner_user_id, session_id, request_id
                     FROM runtime_messages WHERE is_final = 1) done
      WHERE done.owner_user_id = m.owner_user_id
        AND done.session_id = m.session_id
        AND done.request_id = m.request_id);

UPDATE runtime_messages m
JOIN (
    SELECT message_id FROM (
        SELECT message_id,
               ROW_NUMBER() OVER (
                   PARTITION BY owner_user_id, session_id, request_id
                   ORDER BY created_at DESC, message_id DESC) AS rn
        FROM runtime_messages
        WHERE role = 'assistant' AND visibility = 'visible'
          AND request_id IS NOT NULL
    ) ranked WHERE rn = 1
) latest ON latest.message_id = m.message_id
JOIN runtime_work_items w
  ON w.work_class = 'run' AND w.state = 'completed'
 AND w.request_id = m.request_id
 AND w.owner_user_id = m.owner_user_id
SET m.is_final = 1, m.message_kind = 'final'
WHERE m.is_final = 0
  AND NOT EXISTS (
      SELECT 1 FROM (SELECT owner_user_id, session_id, request_id
                     FROM runtime_messages WHERE is_final = 1) done
      WHERE done.owner_user_id = m.owner_user_id
        AND done.session_id = m.session_id
        AND done.request_id = m.request_id);
