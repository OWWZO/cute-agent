-- 业务指标字典：把"指标名 → 口径表达式"从提示词搬进元数据，供 get_model_schema 返回、
-- 供 run_sql 以 metric:<code> 确定性展开。空表时工具不返回 metrics 字段，旧行为不变。
CREATE TABLE IF NOT EXISTS chat_metric (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  metric_code varchar(100) NOT NULL COMMENT '指标编码，SQL 中以 metric:<code> 引用',
  display_name varchar(200) NOT NULL COMMENT '指标中文名',
  synonyms varchar(500) DEFAULT NULL COMMENT '同义词，逗号分隔',
  model_code varchar(50) NOT NULL COMMENT '归属模型编码',
  formula varchar(1000) NOT NULL COMMENT '口径表达式，例如 pay_amount - refund_amount',
  aggregation varchar(20) DEFAULT NULL COMMENT '默认聚合方式 sum/count/avg/min/max',
  unit varchar(20) DEFAULT NULL COMMENT '单位',
  time_column varchar(100) DEFAULT NULL COMMENT '时间口径列',
  default_filter varchar(500) DEFAULT NULL COMMENT '口径默认过滤条件',
  description varchar(500) DEFAULT NULL COMMENT '指标说明',
  status tinyint NOT NULL DEFAULT '1' COMMENT '是否启用：1是/0否',
  PRIMARY KEY (id),
  UNIQUE KEY uk_chat_metric_code (metric_code),
  KEY idx_chat_metric_model (model_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='问数业务指标字典';
