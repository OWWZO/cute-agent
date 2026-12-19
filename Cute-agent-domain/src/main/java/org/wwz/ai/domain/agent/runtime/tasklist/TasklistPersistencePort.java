package org.wwz.ai.domain.agent.runtime.tasklist;

import java.util.List;
import java.util.Optional;

/**
 * 会话 Todo + 后台任务持久化端口（非 Execution Ledger）。
 * <p>写入失败必须抛出异常，由 {@link SessionTaskListStore} 捕获后保持旧快照并返回
 * {@code persisted=false}；实现方不得静默吞并失败。</p>
 */
public interface TasklistPersistencePort {

    /** 可能返回 {@code null}；调用方需做空值兜底。 */
    List<SessionTaskItem> loadTodos(String sessionId);

    /**
     * 整表替换：软删旧行后写入新列表（可为空列表表示清空）。
     *
     * @throws RuntimeException 持久化失败；调用方据此拒绝发布内存快照
     */
    void replaceTodos(String sessionId, List<SessionTaskItem> items);

    /** 可能返回 {@code null}；调用方需做空值兜底。 */
    List<RuntimeBackgroundTask> loadBackgroundTasks(String sessionId);

    Optional<RuntimeBackgroundTask> findBackgroundTask(String sessionId, String taskId);

    /** 按 taskId 反查后台任务（shell session_id 即 taskId），不依赖内存 watch 表。 */
    default Optional<RuntimeBackgroundTask> findBackgroundTaskById(String taskId) {
        return Optional.empty();
    }

    /** 直聊/唤醒按子会话反查仍在运行或等待的逻辑任务。 */
    default Optional<RuntimeBackgroundTask> findActiveBackgroundTaskByChildSessionId(String childSessionId) {
        return Optional.empty();
    }

    /** 查询该父会话直接拥有的后台任务；用于会话级 backgroundWorks/名册投影。 */
    default List<RuntimeBackgroundTask> findBackgroundTasksByParentSessionId(String parentSessionId,
                                                                              int limit) {
        return List.of();
    }

    /** 只查询该父会话直接拥有、仍在运行的后台任务。 */
    default List<RuntimeBackgroundTask> findActiveBackgroundTasksByParentSessionId(String parentSessionId,
                                                                                    int limit) {
        return List.of();
    }

    /** 按子会话 ID 批量读取该父会话直接拥有的后台任务。 */
    default List<RuntimeBackgroundTask> findBackgroundTasksByParentSessionIdAndChildSessionIds(
            String parentSessionId,
            List<String> childSessionIds,
            int limit) {
        return List.of();
    }

    /** 查询没有子会话、已终态的后台任务，供目录第一页和总数补齐。 */
    default List<RuntimeBackgroundTask> findTerminalUnboundBackgroundTasksByParentSessionId(
            String parentSessionId,
            int limit) {
        return List.of();
    }

    /** 统计没有子会话、已终态的后台任务数量。 */
    default int countTerminalUnboundBackgroundTasksByParentSessionId(String parentSessionId) {
        return 0;
    }

    /** 单实例树控用的 owner 过滤；旧实现未支持时返回空列表。 */
    default List<RuntimeBackgroundTask> findRunningBackgroundTasksByOwner(String rootSessionId,
                                                                          String ownerAgentId) {
        return List.of();
    }

    /** 创建前执行器拒绝时删除尚未对外发布的后台任务登记。 */
    default void deleteBackgroundTask(String sessionId, String taskId) {
    }

    /**
     * 后台任务只做 upsert，没有删除操作：完成/失败/停止的任务行会保留并随会话重新 hydrate。
     * 旧行清理由持久化实现或外部保留策略负责，不在本端口约定内。
     */
    void upsertBackgroundTask(String sessionId, RuntimeBackgroundTask task);
}
