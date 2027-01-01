package org.wwz.ai.domain.agent.memory.file;

import java.util.List;
import java.util.Map;

/**
 * 长期记忆文件层 + 索引端口（spec 034 第 4 批）。
 * 文件层为真相源（每用户 Home 下 MEMORY.md / memory/**），本端口是
 * claim/entries/search documents 投影与搜索、溯源、遗忘、ledger_sql 的读写面。
 * owner 一律服务端注入，调用方不得自报他人 owner。
 */
public interface MemoryIndexPort {

    /** 核心层注入文本（MEMORY.md，40000 字符上限）。 */
    String readCore(String ownerUserId);

    /** 确保记忆目录骨架与核心文件就位并完成首次投影。 */
    Map<String, Object> ensureMaterialized(String ownerUserId);

    /** 文件写入事件：落 runtime_events + runtime_outbox 并同步投影。 */
    void onMemoryFileWritten(String ownerUserId, String path, String sessionId, String origin);

    /** 投影单个文件内容（claim/entries/search documents，content_hash 幂等）。 */
    void projectFile(String owner, String path, String content, String origin, String sessionId);

    /** 手动改文件对账：diff 重建变化段，对账不上标 pending_review。 */
    Map<String, Object> reconcile(String ownerUserId);

    /** 两层搜索：提炼结论在前、对话原文在后；原文只含用户输入与 Agent 最终回复。 */
    Map<String, Object> search(String ownerUserId, List<String> queries, int maxResults, double minScore);

    /** 读记忆文件行段；路径穿越/越界拒绝。Agent 工具面默认 200 行。 */
    Map<String, Object> get(String ownerUserId, String path, int from, int lines);

    /** 全量读记忆文件（编辑面专用）：不截断，保存回写不会丢尾。 */
    Map<String, Object> getFull(String ownerUserId, String path);

    /** 溯源：claim ID、memory:// URI 或 MEMORY.md#L7。 */
    Map<String, Object> explain(String ownerUserId, String target);

    /** 原消息与前后上下文，或按 chat 分页；只含用户与助手可见轮次。 */
    Map<String, Object> chatReadMessages(String ownerUserId, String messageId, String chatId,
                                         int before, int after);

    /** 遗忘计划：只出清单不执行。 */
    Map<String, Object> forgetPlan(String ownerUserId, String query);

    /** 按已确认计划全链路清理并写审计 event。 */
    Map<String, Object> forgetConfirm(String ownerUserId, String planId);

    /**
     * 同上，并抑制本轮 run 结束时的原文瘦索引：遗忘当轮的用户输入与
     * 最终回复都含被遗忘内容，若照常索引会把刚删掉的内容重新写回
     * search documents，memory_search 随即再次命中。sessionId 为空时
     * 退化为无抑制的普通清理（HTTP 面）。
     */
    default Map<String, Object> forgetConfirm(String ownerUserId, String planId,
                                              String sessionId) {
        return forgetConfirm(ownerUserId, planId);
    }

    /** ledger_sql：安全视图 + AST 改写 + owner 强制；主全查、子查子树。 */
    Map<String, Object> ledgerSql(String ownerUserId, String sessionId, boolean subAgent,
                                  String sql, int maxRows);

    /** 原文瘦索引：只收用户输入与 Agent 最终回复，工具结果永不进。 */
    /** 瘦索引失败入 outbox 重试（不吞异常）；默认空实现供测试替身。 */
    default void enqueueRunIndexRetry(String ownerUserId, String sessionId, String requestId,
                                      String userText, String finalText) {
    }

    void indexRunMessages(String ownerUserId, String sessionId, String requestId,
                          String userText, String finalText);

    /** flush/review 捕获记账进 work tree（旧 fork 表已删）。 */
    void recordForkWork(String ownerUserId, String sessionId, String requestId, String forkKind,
                        String state, String detailJson, Long durationMs);

    /** 记忆目录文件清单（HTTP 浏览面）。 */
    Map<String, Object> listFiles(String ownerUserId);

    /** 经 HTTP 编辑记忆文件并触发投影。 */
    Map<String, Object> writeFile(String ownerUserId, String path, String content);
}
