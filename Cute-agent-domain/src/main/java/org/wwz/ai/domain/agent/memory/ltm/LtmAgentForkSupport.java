package org.wwz.ai.domain.agent.memory.ltm;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReactImplAgent;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.printer.LogPrinter;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.memory.file.MemoryPaths;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * LTM fork：对齐 Hermes background_review 前缀缓存策略。
 * <ul>
 *   <li>system 原样复用父 frozen prompt（不追加 fork directive）</li>
 *   <li>tools[] schema 与父全量一致（runtime whitelist 只放行 workspace 文件工具）</li>
 *   <li>历史 messages 前缀重放；review/flush 指令仅作为尾部 user</li>
 * </ul>
 */
@Slf4j
public final class LtmAgentForkSupport {

    private static final int FORK_THREADS = 4;
    private static final int FORK_QUEUE_SIZE = 32;
    // 保留原有并发/排队/拒绝语义，只把工作线程切换为虚拟线程。
    private static final ExecutorService FORK_POOL = new ThreadPoolExecutor(
            FORK_THREADS,
            FORK_THREADS,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(FORK_QUEUE_SIZE),
            Thread.ofVirtual().name("ltm-fork-", 1).factory(),
            new ThreadPoolExecutor.AbortPolicy() {
                @Override
                public void rejectedExecution(Runnable r, ThreadPoolExecutor executor) {
                    // 有界队列饱和时必须留下可观测信号，否则调用方只能看到泛化的 rejected 失败。
                    log.warn("ltm fork rejected: poolSize={}, activeCount={}, queueSize={}",
                            executor.getPoolSize(), executor.getActiveCount(), executor.getQueue().size());
                    throw new java.util.concurrent.RejectedExecutionException("ltm fork pool saturated");
                }
            });

    private LtmAgentForkSupport() {
    }

    public static LtmForkRunResult runParityFork(CuteRuntimeDependencies deps,
                                                LtmOwner owner,
                                                String sessionId,
                                                String parentRequestId,
                                                LtmForkParity parity,
                                                String userDirective,
                                                int maxSteps,
                                                long timeoutSeconds,
                                                String forkLabel) {
        if (deps == null || owner == null) {
            return LtmForkRunResult.skipped("deps-or-owner-null");
        }
        if (parity == null) {
            return LtmForkRunResult.skipped("parity-null");
        }
        if (StringUtils.isBlank(userDirective)) {
            return LtmForkRunResult.skipped("blank-directive");
        }

        final String directive = userDirective;
        final int steps = Math.max(1, maxSteps);
        final String label = StringUtils.defaultIfBlank(forkLabel, "fork");
        final String sid = sessionId;
        final String reqId = parentRequestId;
        final LtmOwner forkOwner = owner;
        final CuteRuntimeDependencies forkDeps = deps;
        final LtmForkParity forkParity = parity;
        final String forkRequestId = StringUtils.defaultIfBlank(reqId, "ltm") + "-" + label;

        long startedAt = System.currentTimeMillis();
        // 超时不仅中断线程，还要置协作取消：底层模型/SSE 不响应中断时，
        // Agent 在下一步检查会看到取消标记，停止继续向共享记忆库写入。
        RunCancellation forkCancellation = new RunCancellation();
        Map<String, String> beforeMap;
        try {
            beforeMap = snapshotMemoryLines(forkDeps, forkOwner);
        } catch (Exception e) {
            // 快照失败不能继续跑：否则 after 成功时会把所有既有条目误判成「本轮新增」。
            return LtmForkRunResult.failed(forkRequestId, label, 0,
                    System.currentTimeMillis() - startedAt,
                    "memory snapshot failed: " + e.getClass().getSimpleName()
                            + ": " + StringUtils.left(String.valueOf(e.getMessage()), 300));
        }
        int before = beforeMap.size();
        Callable<LtmForkRunResult> task = () -> {
            AgentExecutionCommand fake = new AgentExecutionCommand();
            fake.setRequestId(forkRequestId);
            fake.setSessionId(sid);

            AgentContext child = AgentContext.builder()
                    .requestId(fake.getRequestId())
                    .sessionId(sid)
                    .query(directive)
                    // 模型侧走 SSE，避免 Cloudflare 120s 整包 JSON 超时；fork 用 LogPrinter，不会推到用户会话。
                    .isStream(true)
                    .skipMemory(false)
                    .ltmSideEffectsDisabled(true)
                    .compactionSuppressed(true)
                    .userId(forkOwner.getId())
                    .ltmOwner(forkOwner)
                    .ltmMemoryContext(null)
                    .toolDispatchWhitelist(forkParity.getDispatchWhitelist())
                    .contextMessages(new ArrayList<>(forkParity.getConversationSnapshot()))
                    .runtimeDependencies(forkDeps)
                    .printer(new LogPrinter(fake))
                    .executionRecorder(null)
                    .agentRunState(null)
                    .build();

            ToolCollection tools = copyParentToolsForFork(forkParity.getParentTools(), child);
            child.setToolCollection(tools);
            child.control().bindCancellation(forkCancellation);

            ReactImplAgent agent = new ReactImplAgent(child);
            agent.setName("ltm-" + label);
            agent.setAskToolCallKind(ExecutionLedgerConstants.CALL_KIND_INTERNAL_LTM_FORK);
            agent.setMaxSteps(steps);
            // LTM fork 的 printer 是 LogPrinter（不推用户会话），正文走 agent_stream 也只进日志，
            // 与主 agent 保持同一套 streamMessageType 逻辑，不再特判。
            // Hermes：原样钉死父 system；无父 system 时才退回默认 React 底座（冷缓存）
            if (forkParity.hasSystemPrompt()) {
                agent.setSystemPrompt(forkParity.getFrozenSystemPrompt());
            }
            agent.run(directive);
            Map<String, String> afterMap = snapshotMemoryLines(forkDeps, forkOwner);
            String writtenJson = buildWrittenEntriesJson(beforeMap, afterMap);
            int applied = countAdded(beforeMap, afterMap);
            return LtmForkRunResult.builder()
                    .status(LtmForkRunResult.STATUS_SUCCESS)
                    .appliedCount(applied)
                    .entriesBefore(before)
                    .entriesAfter(afterMap.size())
                    .durationMs(System.currentTimeMillis() - startedAt)
                    .forkRequestId(forkRequestId)
                    .forkLabel(label)
                    .writtenEntriesJson(writtenJson)
                    .build();
        };

        Future<LtmForkRunResult> future;
        try {
            future = FORK_POOL.submit(task);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return LtmForkRunResult.failed(forkRequestId, label, before,
                    System.currentTimeMillis() - startedAt, "fork executor rejected");
        }
        return awaitFork(future, forkCancellation, forkRequestId, label, before, startedAt, timeoutSeconds);
    }

    /**
     * 等待 fork 结果；超时时同时中断线程并置协作取消，避免超时结果返回后任务继续写共享记忆库。
     */
    static LtmForkRunResult awaitFork(Future<LtmForkRunResult> future,
                                      RunCancellation cancellation,
                                      String forkRequestId,
                                      String label,
                                      int before,
                                      long startedAt,
                                      long timeoutSeconds) {
        try {
            LtmForkRunResult result = future.get(Math.max(5L, timeoutSeconds), TimeUnit.SECONDS);
            if (result == null) {
                return LtmForkRunResult.failed(forkRequestId, label, before,
                        System.currentTimeMillis() - startedAt, "null result");
            }
            if (result.getDurationMs() <= 0) {
                result.setDurationMs(System.currentTimeMillis() - startedAt);
            }
            return result;
        } catch (TimeoutException e) {
            future.cancel(true);
            cancellation.cancel("ltm fork timeout");
            return LtmForkRunResult.timeout(forkRequestId, label, before,
                    System.currentTimeMillis() - startedAt);
        } catch (Exception e) {
            return LtmForkRunResult.failed(forkRequestId, label, before,
                    System.currentTimeMillis() - startedAt,
                    e.getClass().getSimpleName() + ": " + StringUtils.left(String.valueOf(e.getMessage()), 500));
        }
    }

    /**
     * 复制父 tools 映射（schema 对齐），再 bind 到 fork context；
     * fork 工具池即父池中的 workspace 文件工具（whitelist 在执行层收敛）。
     */
    public static ToolCollection copyParentToolsForFork(ToolCollection parent, AgentContext child) {
        ToolCollection copy = new ToolCollection();
        if (parent != null) {
            copy.setMcpToolExecutor(parent.getMcpToolExecutor());
            copy.restoreTaskScopedState(parent.snapshotTaskScopedState());
            if (parent.getToolMap() != null) {
                for (Map.Entry<String, BaseTool> entry : parent.getToolMap().entrySet()) {
                    if (entry.getValue() != null) {
                        copy.addTool(entry.getValue());
                    }
                }
            }
            if (parent.getMcpToolMap() != null) {
                for (Map.Entry<String, McpToolInfo> entry : parent.getMcpToolMap().entrySet()) {
                    if (entry.getValue() != null) {
                        copy.addMcpTool(entry.getValue());
                    }
                }
            }
            if (parent.getDeferredToolCatalog() != null) {
                copy.setDeferredToolCatalog(parent.getDeferredToolCatalog());
            }
        }
        // 工具全部无状态：context 由 execute(input, context) 传入，只需绑 collection 自身。
        copy.setAgentContext(child);
        return copy;
    }

    /**
     * 记忆文件行快照：MEMORY.md + memory/topics/*.md 的非空行集合，
     * 用于估算 fork 本轮新增条目（文件层为真相源，spec 034 第 4 批）。
     * Home 不可用时返回空快照（applied 估算为 0，不阻断 fork）。
     */
    private static Map<String, String> snapshotMemoryLines(CuteRuntimeDependencies deps,
                                                           LtmOwner owner) {
        Map<String, String> out = new LinkedHashMap<>();
        HomeFileClient client = deps == null ? null : deps.getOptionalHomeFileClient();
        if (client == null || !client.isAvailable() || owner == null) {
            return out;
        }
        List<String> paths = new ArrayList<>(List.of(MemoryPaths.CORE_PATH));
        try {
            HomeFileClient.HomeGlob glob = client.glob(owner.getId(),
                    "memory/topics/*.md", "", "", 100);
            if (glob != null && glob.filenames() != null) {
                paths.addAll(glob.filenames());
            }
        } catch (RuntimeException e) {
            log.debug("ltm fork snapshot glob failed: {}", e.toString());
        }
        for (String path : paths) {
            try {
                HomeFileClient.HomeRead read = client.read(owner.getId(), path, "",
                        HomeFileClient.ReadOptions.bytes(0, 1024L * 1024));
                if (read == null || !read.exists() || read.content() == null) {
                    continue;
                }
                for (String line : read.content().split("\n")) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                        out.put(path + "\u0001" + trimmed, trimmed);
                    }
                }
            } catch (RuntimeException e) {
                log.debug("ltm fork snapshot read failed path={}: {}", path, e.toString());
            }
        }
        return out;
    }

    private static int countAdded(Map<String, String> before, Map<String, String> after) {
        if (after == null || after.isEmpty()) {
            return 0;
        }
        Set<String> beforeKeys = before == null ? Set.of() : before.keySet();
        int n = 0;
        for (String k : after.keySet()) {
            if (!beforeKeys.contains(k)) {
                n++;
            }
        }
        return n;
    }

    private static String buildWrittenEntriesJson(Map<String, String> before,
                                                  Map<String, String> after) {
        JSONArray added = new JSONArray();
        JSONArray removed = new JSONArray();
        Set<String> beforeKeys = before == null ? Set.of() : before.keySet();
        Set<String> afterKeys = after == null ? Set.of() : after.keySet();
        if (after != null) {
            for (Map.Entry<String, String> e : after.entrySet()) {
                if (!beforeKeys.contains(e.getKey())) {
                    added.add(toEntryJson(e.getKey()));
                }
            }
        }
        if (before != null) {
            for (Map.Entry<String, String> e : before.entrySet()) {
                if (!afterKeys.contains(e.getKey())) {
                    removed.add(toEntryJson(e.getKey()));
                }
            }
        }
        JSONObject root = new JSONObject(true);
        root.put("added", added);
        root.put("removed", removed);
        root.put("added_count", added.size());
        root.put("removed_count", removed.size());
        return root.toJSONString();
    }

    private static JSONObject toEntryJson(String key) {
        JSONObject o = new JSONObject(true);
        if (key != null && key.contains("\u0001")) {
            int i = key.indexOf('\u0001');
            o.put("path", key.substring(0, i));
            o.put("content", key.substring(i + 1));
        } else {
            o.put("content", key);
        }
        return o;
    }

    /** @see LtmPromptGuidance#FLUSH_DIRECTIVE */
    public static final String FLUSH_DIRECTIVE = LtmPromptGuidance.FLUSH_DIRECTIVE;

    /** @see LtmPromptGuidance#REVIEW_DIRECTIVE */
    public static final String REVIEW_DIRECTIVE = LtmPromptGuidance.REVIEW_DIRECTIVE;
}
