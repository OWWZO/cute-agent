-- 共享 Home 阶段3：通用文件记录 + 会话状态迁库（计划 5.8/5.11）。
-- file_record 一张表管所有用户文件（purpose 区分场景），
-- status 走 pending -> ready/failed/expired；字节真相在 Python Home。
-- session_state 存已读/CuteUi目录/技能视图/计划四类会话私有记性，
-- 主键 (session_id, kind)，旧磁盘 JSON 状态文件随之删除、不迁移存量。
CREATE TABLE IF NOT EXISTS file_record (
    id         VARCHAR(64)  NOT NULL COMMENT '文件记录ID（UUID）',
    owner_id   VARCHAR(64)  NOT NULL COMMENT '用户ID（Home owner）',
    purpose    VARCHAR(32)  NOT NULL COMMENT 'attachment/skill/avatar/artifact/...',
    session_id VARCHAR(128) NULL COMMENT '绑定会话（可空）',
    name       VARCHAR(512) NULL COMMENT '原始文件名',
    home_path  VARCHAR(1024) NULL COMMENT 'Home相对逻辑路径',
    size       BIGINT       NULL COMMENT '字节数',
    hash       VARCHAR(64)  NULL COMMENT 'sha256 hex',
    status     VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending/ready/failed/expired',
    meta_json  JSON         NULL COMMENT 'Python提取的元数据（页数/工作表数等）',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_file_record_owner_status (owner_id, status, created_at),
    KEY idx_file_record_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通用文件记录（阶段3直连传输记账）';

CREATE TABLE IF NOT EXISTS session_state (
    session_id   VARCHAR(128) NOT NULL COMMENT '会话ID（含子Agent sub_ 前缀）',
    kind         VARCHAR(32)  NOT NULL COMMENT 'workspace_read/cuteui_catalog/skill_view/plan',
    payload_json JSON         NOT NULL COMMENT '状态载荷',
    version      BIGINT       NOT NULL DEFAULT 1 COMMENT '乐观版本，upsert自增',
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (session_id, kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话私有状态（阶段3迁库，替代磁盘JSON）';
