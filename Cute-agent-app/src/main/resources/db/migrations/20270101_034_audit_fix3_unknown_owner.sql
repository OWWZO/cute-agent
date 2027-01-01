-- 034 审计修复第 1 阶段：owner 'unknown' 兜底违反 FR-012。
-- 应用已改为归属不明 fail-closed（空或 'unknown' 不读写、不落共享桶）。
-- 存量处理：所有 owner_user_id 可空的业务表里 'unknown' 置 NULL，
-- 表示归属不明、默认不可见，保留数据供人工核对归属后回填；
-- owner 列 NOT NULL 的表不处理（其 'unknown' 行需人工核对，见汇报）。
-- 用 BINARY 比较避开各表 COLLATE 不一致。幂等，可重复执行。

DROP PROCEDURE IF EXISTS cute_fix_unknown_owner;
DELIMITER $$
CREATE PROCEDURE cute_fix_unknown_owner()
BEGIN
    DECLARE done INT DEFAULT 0;
    DECLARE tbl VARCHAR(128);
    DECLARE cur CURSOR FOR
        SELECT c.table_name
        FROM information_schema.columns c
        JOIN information_schema.tables t
          ON t.table_schema = c.table_schema AND t.table_name = c.table_name
        WHERE c.table_schema = DATABASE()
          AND c.column_name = 'owner_user_id'
          AND c.is_nullable = 'YES'
          AND t.table_type = 'BASE TABLE';
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;
    OPEN cur;
    read_loop: LOOP
        FETCH cur INTO tbl;
        IF done THEN
            LEAVE read_loop;
        END IF;
        SET @sql = CONCAT('UPDATE `', tbl,
            '` SET owner_user_id = NULL WHERE BINARY owner_user_id = BINARY ''unknown''');
        PREPARE stmt FROM @sql;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END LOOP;
    CLOSE cur;
END$$
DELIMITER ;
CALL cute_fix_unknown_owner();
DROP PROCEDURE IF EXISTS cute_fix_unknown_owner;