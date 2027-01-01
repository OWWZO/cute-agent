package org.wwz.ai.domain.agent.adapter.port;

import java.util.Map;

/**
 * 会话状态端口（阶段3，5.11）：已读/CuteUi 目录/技能视图/计划四类
 * 会话私有记性进 Java MySQL {@code agent_restart_checkpoints}，不走文件通道、
 * 不落磁盘 JSON。装配一条查询捞全部 kind，轮次结束 upsert 写回。
 */
public interface SessionStatePort {

    String KIND_WORKSPACE_READ = "workspace_read";
    String KIND_CUTEUI_CATALOG = "cuteui_catalog";
    String KIND_SKILL_VIEW = "skill_view";
    String KIND_PLAN = "plan";

    /** 该会话全部 kind 的 payload_json；无记录返回空 Map。 */
    Map<String, String> loadAll(String sessionId);

    String load(String sessionId, String kind);

    void upsert(String sessionId, String kind, String payloadJson);

    void delete(String sessionId, String kind);
}
