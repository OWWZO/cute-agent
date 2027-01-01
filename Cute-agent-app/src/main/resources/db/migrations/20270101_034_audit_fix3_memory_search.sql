-- 034 审计修复第 3 阶段（缺口 10/13）：memory_search 切 ngram MATCH。
-- memory_claims.claim_text / memory_entries.body_text 补 FULLTEXT ngram
-- 索引（runtime_search_documents.search_text 已有）；查询侧布尔模式
-- 多词 OR，短词/零命中回退转义 LIKE（口径见 JdbcMemoryIndexService）。
-- memory_entry_attributes 空壳表退役：从无写入方，属性信息已由
-- claim kind/subject 与 entries 列承载，删表不留兼容。
SET @idx := (SELECT COUNT(*) FROM information_schema.statistics
             WHERE table_schema = DATABASE() AND table_name = 'memory_claims'
               AND index_name = 'ft_memory_claims_text');
SET @sql := IF(@idx = 0,
  'ALTER TABLE memory_claims ADD FULLTEXT KEY ft_memory_claims_text (claim_text) WITH PARSER ngram',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx := (SELECT COUNT(*) FROM information_schema.statistics
             WHERE table_schema = DATABASE() AND table_name = 'memory_entries'
               AND index_name = 'ft_memory_entries_body');
SET @sql := IF(@idx = 0,
  'ALTER TABLE memory_entries ADD FULLTEXT KEY ft_memory_entries_body (body_text) WITH PARSER ngram',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

DROP TABLE IF EXISTS memory_entry_attributes;
