-- =============================================================================
-- 迁移模板单源（correct 类 9 落地，2027-01-02）
--
-- 背景：旧核心表是 utf8mb4_unicode_ci，新表若不写 COLLATE 会吃 MySQL 8
-- 默认 utf8mb4_0900_ai_ci，两边字符串列 JOIN/比较直接报
-- "Illegal mix of collations"。034 第 5/6/7/8 批同日连犯四次。
--
-- 规矩：新建表一律从本模板抄，CHARSET/COLLATE 写死 utf8mb4 +
-- utf8mb4_unicode_ci，不许省略、不许用 0900。确需偏离时在该行尾加
-- 注释 `-- collation-allow: <理由>`，检查脚本只认这个显式标注。
-- 强制者：scripts/check_migration_collation.py（CI db-guards job），
-- 只查本次变更的迁移文件，存量不追溯。
-- 本文件是模板，不要被迁移执行器当作迁移跑（不在 migrations/ 下）。
-- =============================================================================

CREATE TABLE IF NOT EXISTS example_table (
    id CHAR(36) NOT NULL COMMENT '主键',
    owner_user_id CHAR(36) NOT NULL COMMENT '所属用户',
    name VARCHAR(255) NOT NULL DEFAULT '' COMMENT '名称',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_example_owner (owner_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='示例表，抄我改名';
