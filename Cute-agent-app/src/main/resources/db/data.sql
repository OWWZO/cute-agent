-- spec 034 第 6 批：sales_data 已移出生产 schema，示例数据本体见 db/examples/sales_data.sql。
-- 这里只登记示例数据集 resource（系统行 owner=system，runtime_resources.owner_user_id 已收紧 NOT NULL）；问数演示前手动导入示例 SQL 建 sales_data 示例表。
INSERT INTO runtime_resources (resource_id, owner_user_id, purpose, home_path, storage_key, file_name,
    mime_type, status, metadata_json, deleted, created_at, updated_at)
SELECT UUID(), 'system', 'example_dataset', 'db/examples/sales_data.sql', 'examples/sales_data.sql',
    'sales_data.sql', 'application/sql', 'ready',
    JSON_OBJECT('dataset', 'sales_data', 'kind', 'example'), 0, NOW(3), NOW(3)
WHERE NOT EXISTS (SELECT 1 FROM runtime_resources WHERE storage_key = 'examples/sales_data.sql');
