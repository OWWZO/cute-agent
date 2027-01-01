-- 034 收尾：sessions 瘦身评估结论——channel_* 与 latest_* 保留，只同步列注释。
-- channel_chat_type/channel_target_id/channel_last_msg_id/channel_last_received_at 是
-- ChannelTerminalPushService 的回复路由真相；chat_bindings 无 chat_type 列，
-- external_chat_id 是绑定对话而非回复目标（群/单聊 target 语义不同），
-- 盲迁会改回复行为且存量回填正确性无法在不碰活库下核实，故保留。
-- latest_query_text/latest_summary_text 是列表与 LIKE 搜索缓存，带结算语义
-- （摘要读取失败不覆盖 latest_summary_text、列表 LEFT 241 截断），
-- 改 join runtime_messages 派生会改变语义，故保留。
-- seq_no/event_seq/timeline_seq/session_kind/root_session_id 不动。幂等，可重复执行。
ALTER TABLE sessions
    MODIFY channel_chat_type VARCHAR(32) NULL COMMENT '渠道回复路由真相，chat_bindings 无此列、target 语义不同，暂不迁出',
    MODIFY channel_target_id VARCHAR(128) NULL COMMENT '渠道回复目标，与 chat_bindings.external_chat_id 语义不同，暂不迁出',
    MODIFY latest_query_text MEDIUMTEXT NULL COMMENT '列表/搜索缓存，带结算语义，不改 join 派生',
    MODIFY latest_summary_text MEDIUMTEXT NULL COMMENT '列表缓存，摘要失败不覆盖，不改 join 派生';
