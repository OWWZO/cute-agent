package org.wwz.ai.domain.agent.runtime.tasklist;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话级 Todo 任务列表。
 * 可选挂载 {@link TasklistPersistencePort} 实现跨 run 持久化。
 */
@Slf4j
public class SessionTaskListStore {

    private final String listId;
    /** 不可变有序快照；读者要么看到旧列表，要么看到新列表，不会看到半更新状态。 */
    private volatile List<SessionTaskItem> snapshot = List.of();
    private final TasklistPersistencePort persistence;

    public SessionTaskListStore(String listId) {
        this(listId, null);
    }

    public SessionTaskListStore(String listId, TasklistPersistencePort persistence) {
        this.listId = StringUtils.defaultIfBlank(listId, "default");
        this.persistence = persistence;
        hydrate();
    }

    public String getListId() {
        return listId;
    }

    private void hydrate() {
        if (persistence == null) {
            return;
        }
        try {
            List<SessionTaskItem> loaded = persistence.loadTodos(listId);
            if (loaded != null) {
                Map<String, SessionTaskItem> hydrated = new LinkedHashMap<>();
                for (SessionTaskItem item : loaded) {
                    if (item == null || StringUtils.isBlank(item.getId())) {
                        continue;
                    }
                    hydrated.put(item.getId(), item);
                }
                // 持久化实现可能用无序 Map 回读，hydrate 必须恢复稳定的 id 顺序。
                snapshot = sortedById(new ArrayList<>(hydrated.values()));
            }
        } catch (Exception ignored) {
            // best-effort：hydrate 失败保持空列表
        }
    }

    public List<SessionTaskItem> list() {
        return snapshot;
    }

    private static List<SessionTaskItem> sortedById(List<SessionTaskItem> items) {
        List<SessionTaskItem> ordered = new ArrayList<>(items);
        ordered.sort(Comparator.comparingInt(item -> {
            try {
                return Integer.parseInt(item.getId());
            } catch (NumberFormatException e) {
                return Integer.MAX_VALUE;
            }
        }));
        return List.copyOf(ordered);
    }

    /**
     * 整表替换。
     *
     * @param previous  替换前的列表，供调用方计算差异
     * @param persisted 是否落库成功；false 表示内存已回滚，调用方必须按失败返回
     */
    public record ReplaceResult(List<SessionTaskItem> previous, boolean persisted) {
    }

    public synchronized ReplaceResult replaceAll(List<Map<String, Object>> todoMaps) {
        List<SessionTaskItem> oldSnapshot = list();
        List<Map<String, Object>> rawItems = todoMaps == null ? List.of() : todoMaps;

        // 先校验并构造完整的新列表，任何非法 status 都在清空旧状态之前抛出；
        // 否则一次被拒绝的写入会先清空内存列表，而持久化列表仍保留旧值。
        List<SessionTaskItem> newItems = new ArrayList<>();
        int nextId = 0;
        for (Map<String, Object> raw : rawItems) {
            if (raw == null) {
                continue;
            }
            String status = normalizeStatus(String.valueOf(
                    firstNonNull(raw.get("status"), SessionTaskItem.STATUS_PENDING)));
            String content = firstNonBlank(
                    str(raw.get("content")),
                    str(raw.get("subject")),
                    str(raw.get("description")));
            if (StringUtils.isBlank(content)) {
                continue;
            }
            String activeForm = StringUtils.trimToNull(str(raw.get("activeForm")));
            String description = firstNonBlank(str(raw.get("description")), content);
            String subject = firstNonBlank(str(raw.get("subject")), content);
            newItems.add(SessionTaskItem.builder()
                    .id(String.valueOf(++nextId))
                    .subject(subject.trim())
                    .description(description.trim())
                    .activeForm(activeForm)
                    .status(status)
                    .build());
        }

        List<SessionTaskItem> newSnapshot = sortedById(newItems);
        if (!persistReplace(newSnapshot)) {
            // 持久化失败：共享快照从未改动，读者继续看到旧列表，无需回滚。
            return new ReplaceResult(oldSnapshot, false);
        }
        snapshot = newSnapshot;
        return new ReplaceResult(oldSnapshot, true);
    }

    public List<Map<String, Object>> toClientTaskList() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (SessionTaskItem item : list()) {
            result.add(item.toDetailMap());
        }
        return result;
    }

    public Map<String, Object> toClientSnapshot() {
        // 只读一次共享 map 并按同一份列表计算所有计数，避免并发增删时 total/计数器与 tasks 对不上。
        List<SessionTaskItem> items = list();
        List<Map<String, Object>> taskMaps = new ArrayList<>(items.size());
        long pending = 0;
        long inProgress = 0;
        long completed = 0;
        for (SessionTaskItem item : items) {
            taskMaps.add(item.toDetailMap());
            if (SessionTaskItem.STATUS_PENDING.equals(item.getStatus())) {
                pending++;
            } else if (SessionTaskItem.STATUS_IN_PROGRESS.equals(item.getStatus())) {
                inProgress++;
            } else if (SessionTaskItem.STATUS_COMPLETED.equals(item.getStatus())) {
                completed++;
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("listId", listId);
        body.put("tasks", taskMaps);
        body.put("total", items.size());
        body.put("pending", pending);
        body.put("inProgress", inProgress);
        body.put("completed", completed);
        return body;
    }

    private boolean persistReplace(List<SessionTaskItem> items) {
        if (persistence == null) {
            return true;
        }
        try {
            persistence.replaceTodos(listId, items == null ? List.of() : items);
            return true;
        } catch (Exception e) {
            // 持久化仍是 best-effort：落库失败不能让 Agent 主循环失败。
            // 但绝不能静默——否则内存与数据库分叉，只在刷新时暴露成「Todo 回到初始态」。
            log.error("session todo persist failed, listId={}, items={}",
                    listId, items == null ? 0 : items.size(), e);
            return false;
        }
    }

    /**
     * replaceAll 之前的状态预校验：非法值必须在清空旧列表前被拒绝。
     * <p>与 {@link #normalizeStatus(String)} 共用同一套别名规则，避免工具侧和存储侧判断漂移。</p>
     */
    public static boolean isSupportedStatus(String status) {
        if (StringUtils.isBlank(status)) {
            return false;
        }
        try {
            normalizeStatus(status);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String normalizeStatus(String status) {
        String normalized = status.trim().toLowerCase().replace('-', '_');
        return switch (normalized) {
            case SessionTaskItem.STATUS_PENDING,
                 SessionTaskItem.STATUS_IN_PROGRESS,
                 SessionTaskItem.STATUS_COMPLETED -> normalized;
            case "inprogress" -> SessionTaskItem.STATUS_IN_PROGRESS;
            case "done" -> SessionTaskItem.STATUS_COMPLETED;
            default -> throw new IllegalArgumentException(
                    "非法 status: " + status + "，允许: pending | in_progress | completed");
        };
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (StringUtils.isNotBlank(v)) {
                return v;
            }
        }
        return "";
    }

    private static Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }
}
