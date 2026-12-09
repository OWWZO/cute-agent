SET @schema_name = DATABASE();

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'chat_model_schema'
      AND COLUMN_NAME = 'metric_formula'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE chat_model_schema ADD COLUMN metric_formula VARCHAR(500) NULL COMMENT ''口径公式，例如 pay_amount - refund_amount'' AFTER analyze_suggest',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'chat_model_schema'
      AND COLUMN_NAME = 'aggregation'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE chat_model_schema ADD COLUMN aggregation VARCHAR(20) NULL COMMENT ''默认聚合方式 sum/count/avg/min/max'' AFTER metric_formula',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'chat_model_schema'
      AND COLUMN_NAME = 'default_filter'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE chat_model_schema ADD COLUMN default_filter VARCHAR(500) NULL COMMENT ''默认过滤条件，例如 status <> ''''cancelled'''''' AFTER aggregation',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'chat_model_schema'
      AND COLUMN_NAME = 'is_time_field'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE chat_model_schema ADD COLUMN is_time_field TINYINT NOT NULL DEFAULT 0 COMMENT ''是否时间字段：0否/1是'' AFTER default_filter',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS chat_model_relation (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  from_model varchar(50) NOT NULL COMMENT '左模型编码',
  from_column varchar(100) NOT NULL COMMENT '左模型列标识',
  to_model varchar(50) NOT NULL COMMENT '右模型编码',
  to_column varchar(100) NOT NULL COMMENT '右模型列标识',
  join_type varchar(20) NOT NULL DEFAULT 'many_to_one' COMMENT '关系类型：many_to_one/one_to_many/one_to_one',
  description varchar(200) NOT NULL DEFAULT '' COMMENT '关系说明，例如 下单客户',
  enabled tinyint NOT NULL DEFAULT '1' COMMENT '是否启用：1是/0否',
  PRIMARY KEY (id),
  KEY idx_from_model (from_model, enabled),
  KEY idx_to_model (to_model, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='问数模型关系（JOIN 提示与白名单）';
