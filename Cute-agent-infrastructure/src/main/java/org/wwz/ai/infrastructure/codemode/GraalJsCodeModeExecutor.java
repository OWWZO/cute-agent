package org.wwz.ai.infrastructure.codemode;

import com.alibaba.fastjson.JSON;
import org.apache.commons.lang3.StringUtils;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeErrorCode;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeExecutorPort;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeRequest;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeRequestValidator;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeResult;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * GraalJS 实现：在当前 JVM 内执行 JavaScript，把 browser / host / workspace 编排成一次调用。
 * <p>
 * 安全边界是"最小权限 Context + capability 各自限权"两层，<b>不是强沙箱</b>：
 * 同 JVM 模式无法绝对保证恶意脚本不会耗尽 CPU 或内存，只能保证
 * 不暴露 Java 类 / 文件系统 / 进程 / 网络，且超时与取消能中断执行。
 * </p>
 */
public class GraalJsCodeModeExecutor implements CodeModeExecutorPort {

    /** JS 包装器：固定 main(context) 入口，不支持 require / import / ES Module。 */
    private static final String WRAPPER = """
            (function () {
              "use strict";
            %s
              if (typeof main !== 'function') {
                __fail("CODE_MODE_INVALID_SOURCE", "main(context) is not defined");
                return undefined;
              }
              (async function () {
                try {
                  const __r = await main(__cuteContext);
                  __complete(__r);
                } catch (__e) {
                  __fail(null, __e && __e.message ? __e.message : String(__e));
                }
              })();
              return undefined;
            })()
            """;

    private final CodeModeProperties properties;
    private final WorkspaceService workspaceService;
    private final ScheduledExecutorService watchdog;
    private final CodeModeHeapGuard heapGuard = CodeModeHeapGuard.shared();
    // workspaceFile 源码按哈希内存 LRU 缓存（5.10）：stat 哈希未变不重读全文。
    private final java.util.Map<String, String[]> scriptCache =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, String[]> e) {
                    return size() > 32;
                }
            });

    public GraalJsCodeModeExecutor(CodeModeProperties properties, WorkspaceService workspaceService) {
        this.properties = properties == null ? new CodeModeProperties() : properties;
        this.workspaceService = workspaceService;
        this.watchdog = Executors.newScheduledThreadPool(1, runnable -> {
            Thread thread = new Thread(runnable, "code-mode-watchdog");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public CodeModeResult execute(CodeModeRequest request, AgentContext agentContext) {
        CodeModeExecutionBudget budget = new CodeModeExecutionBudget(
                resolveTimeout(request),
                this.properties.getMaxTotalMemoryBytes());
        CodeModeFailureCollector failures = new CodeModeFailureCollector();
        if (request == null) {
            return failure(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT, "请求为空", budget, null, failures);
        }
        if (agentContext == null) {
            return failure(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT, "缺少 AgentContext", budget, null, failures);
        }
        if (agentContext.isRunCancelled()) {
            return failure(CodeModeErrorCode.CODE_MODE_CANCELLED, "用户已停止本轮对话", budget, null, failures);
        }
        long cooldownMs = this.properties.getHeapTripCooldownMs();
        if (heapGuard.coolingDown(cooldownMs)) {
            return failure(CodeModeErrorCode.CODE_MODE_MEMORY_LIMIT,
                    "上一次执行触发堆内存熔断，冷却中，剩余 "
                            + heapGuard.remainingCooldownMs(cooldownMs) + "ms", budget, null, failures);
        }

        CodeModeRequestValidator.Validation validation = CodeModeRequestValidator.validateSourceTarget(
                request.source(),
                request.workspaceFile(),
                maxSourceChars());
        if (!validation.isValid()) {
            return failure(validation.errorCode(), validation.message(), budget, null, failures);
        }

        String source;
        try {
            source = StringUtils.isNotBlank(request.source())
                    ? request.source()
                    : readWorkspaceScript(agentContext, request.workspaceFile());
        } catch (CodeModeExecutionException e) {
            return failure(e.getErrorCode(), e.getMessage(), budget, null, failures);
        }

        String sourceHash = sha256Hex(source.getBytes(StandardCharsets.UTF_8));
        Context context = null;
        CodeModeJsBindings bindings = null;
        ScheduledFuture<?> timeout = null;
        Runnable unregisterAbort = null;
        CodeModeHeapGuard.Handle heapWatch = null;
        BrowserCodeCapability browserCapability = null;
        WorkspaceCodeCapability workspaceCapability = new WorkspaceCodeCapability(
                agentContext, budget, workspaceService, this.properties.getWorkspace());
        try {
            context = GraalJsContextFactory.newContext();
            browserCapability = new BrowserCodeCapability(
                    agentContext, budget, failures, this.properties.getMaxOutputChars());
            bindings = CodeModeJsBindings.bind(
                    context,
                    budget,
                    failures,
                    workspaceCapability,
                    browserCapability,
                    new HostCodeCapability(agentContext, budget, failures, this.properties.getMaxOutputChars(),
                            HostCodeCapability.resolveAvailableTools(agentContext.getRuntimeDependencies())),
                    request.inputs());

            final Context runningContext = context;
            timeout = watchdog.schedule(() -> closeQuietly(runningContext, true),
                    budget.remainingMs(), TimeUnit.MILLISECONDS);
            unregisterAbort = agentContext.registerRunAbort(() -> closeQuietly(runningContext, true));
            heapWatch = heapGuard.watch(context, this.properties);

            context.eval("js", String.format(WRAPPER, source));
            CodeModeResult result = resolve(bindings, budget, sourceHash, failures);
            if (result != null && result.isSuccess()) {
                var report = workspaceCapability.flush();
                if (report.hasConflicts()) {
                    // 逐项冲突报告：冲突项未覆盖外部改动，记 failures 让模型
                    // 重读后重试；producedFiles 剔除未落盘的冲突项。
                    var merged = new java.util.ArrayList<>(result.getFailures());
                    var produced = new java.util.ArrayList<>(result.getProducedFiles());
                    for (var conflict : report.conflicts()) {
                        merged.add(org.wwz.ai.domain.agent.runtime.tool.codemode
                                .CodeModeFailure.builder()
                                .capability("workspace.flush")
                                .args(conflict.path())
                                .error("CODE_MODE_FILE_CONFLICT 文件在执行期间被外部修改，"
                                        + "未覆盖: " + conflict.path()
                                        + "（baseVersion=" + conflict.baseVersion()
                                        + ", currentVersion=" + conflict.currentVersion()
                                        + "），请重读后重试")
                                .build());
                        produced.remove(conflict.path());
                    }
                    result.setFailures(merged);
                    result.setFailedCallCount(
                            result.getFailedCallCount() + report.conflicts().size());
                    result.setProducedFiles(produced);
                }
            }
            return result;
        } catch (PolyglotException e) {
            if (e.isCancelled()) {
                if (heapWatch != null && heapWatch.tripped()) {
                    return failure(CodeModeErrorCode.CODE_MODE_MEMORY_LIMIT,
                            "堆内存使用超过阈值，已终止本次执行", budget, sourceHash, failures);
                }
                return agentContext.isRunCancelled()
                        ? failure(CodeModeErrorCode.CODE_MODE_CANCELLED, "用户已停止本轮对话", budget, sourceHash, failures)
                        : failure(CodeModeErrorCode.CODE_MODE_TIMEOUT,
                        "Code Mode 执行超时（" + resolveTimeout(request) + "ms）", budget, sourceHash, failures);
            }
            if (e.isSyntaxError()) {
                return failure(CodeModeErrorCode.CODE_MODE_INVALID_SOURCE,
                        "JavaScript 语法错误：" + e.getMessage()
                                + "（code_mode 只接受 JavaScript；Python 请用 code_execution）",
                        budget, sourceHash, failures);
            }
            // 采样窗口内的一次性大分配会先于熔断打穿堆，统一按内存上限归类
            if (isOutOfMemory(e)) {
                return failure(CodeModeErrorCode.CODE_MODE_MEMORY_LIMIT,
                        "堆内存耗尽，已终止本次执行", budget, sourceHash, failures);
            }
            return failure(bindings == null || bindings.errorCode() == null
                            ? CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR
                            : CodeModeErrorCode.valueOf(bindings.errorCode()),
                    e.getMessage(), budget, sourceHash, failures);
        } catch (CodeModeExecutionException e) {
            return failure(e.getErrorCode(), e.getMessage(), budget, sourceHash, failures);
        } catch (RuntimeException e) {
            return failure(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "Code Mode 执行失败：" + e.getMessage(), budget, sourceHash, failures);
        } finally {
            // 未提交 spool 一律丢弃删临时文件（成功路径 flush 后此处为空操作）
            workspaceCapability.discardPendingWrites();
            if (browserCapability != null) {
                browserCapability.close();
            }
            if (heapWatch != null) {
                heapWatch.close();
            }
            if (timeout != null) {
                timeout.cancel(false);
            }
            if (unregisterAbort != null) {
                unregisterAbort.run();
            }
            if (context != null) {
                closeQuietly(context, false);
            }
        }
    }

    private CodeModeResult resolve(CodeModeJsBindings bindings,
                                   CodeModeExecutionBudget budget,
                                   String sourceHash,
                                   CodeModeFailureCollector failures) {
        if (bindings.latch().getCount() > 0) {
            // main 是同步且没有走 await 的极少数情况下，给微任务队列一点排空时间
            try {
                bindings.latch().await(Math.min(budget.remainingMs(), 1_000L), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return failure(CodeModeErrorCode.CODE_MODE_CANCELLED, "执行被中断", budget, sourceHash, failures);
            }
        }
        String failureMessage = bindings.failure();
        if (failureMessage != null) {
            String code = bindings.errorCode();
            CodeModeErrorCode errorCode = code == null
                    ? CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR
                    : safeCodeOf(code);
            return failure(errorCode, failureMessage, budget, sourceHash, failures);
        }
        Object result = bindings.result() == null
                ? null
                : GraalJsValueConverter.toJavaObject(bindings.result());
        if (exceedsMaxOutputChars(result)) {
            return failure(CodeModeErrorCode.CODE_MODE_OUTPUT_TOO_LARGE,
                    "返回值序列化后超过上限 " + maxOutputChars(), budget, sourceHash, failures);
        }
        return CodeModeResult.success(result, budget.snapshotLogs(), budget.elapsedMs(),
                budget.snapshotProducedFiles(), budget.toolCallCount(), sourceHash,
                failures.snapshot(), failures.count(), failures.isTruncated());
    }

    private boolean exceedsMaxOutputChars(Object result) {
        try {
            JSON.writeJSONString(new BoundedCharWriter(maxOutputChars()), result);
            return false;
        } catch (OutputLimitExceededException e) {
            return true;
        }
    }

    /**
     * 读取 workspace 内的 .js 脚本。只接受相对路径。
     */
    private String readWorkspaceScript(AgentContext agentContext, String workspaceFile) {
        CodeModeRequestValidator.Validation validation = CodeModeRequestValidator.validateWorkspaceScriptPath(
                workspaceFile);
        if (!validation.isValid()) {
            throw new CodeModeExecutionException(
                    CodeModeErrorCode.valueOf(validation.errorCode()), validation.message());
        }
        // Home 语义优先：经 Home API 按需取源码，哈希命中走 LRU 缓存。
        if (agentContext.getRuntimeDependencies() != null
                && agentContext.getRuntimeDependencies().getOptionalHomeFileClient() != null
                && agentContext.getRuntimeDependencies().getOptionalHomeFileClient().isAvailable()
                && StringUtils.isNotBlank(agentContext.getUserId())) {
            var home = agentContext.getRuntimeDependencies().getOptionalHomeFileClient();
            String cwd = StringUtils.defaultIfBlank(agentContext.getCwd(), "workspace");
            String key = agentContext.getUserId() + "|" + cwd + "|" + workspaceFile.trim();
            try {
                var stat = home.stat(agentContext.getUserId(), workspaceFile.trim(), cwd);
                if (!stat.exists()) {
                    throw new CodeModeExecutionException(
                            CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                            "脚本文件不存在：" + workspaceFile);
                }
                String[] cached = scriptCache.get(key);
                if (cached != null && stat.hash() != null && stat.hash().equals(cached[0])) {
                    return cached[1];
                }
                var read = home.read(agentContext.getUserId(), workspaceFile.trim(), cwd,
                        org.wwz.ai.domain.agent.adapter.port.HomeFileClient.ReadOptions
                                .bytes(0, maxSourceChars() * 4L));
                String src = read.content() != null ? read.content()
                        : new String(java.util.Base64.getDecoder().decode(
                                StringUtils.defaultString(read.contentBase64())),
                                StandardCharsets.UTF_8);
                if (src.length() > maxSourceChars()) {
                    throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_SOURCE,
                            "脚本超过最大字符数 " + maxSourceChars());
                }
                scriptCache.put(key, new String[]{stat.hash(), src});
                return src;
            } catch (CodeModeExecutionException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new CodeModeExecutionException(
                        CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                        "读取脚本失败：" + e.getMessage(), e);
            }
        }
        if (workspaceService == null) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_CAPABILITY_UNAVAILABLE,
                    "workspace 未装配");
        }
        Path workspaceRoot = agentContext.homePhysicalRoot() != null
                ? agentContext.homePhysicalRoot()
                : workspaceService.resolveSessionHomeRoot(
                        agentContext.getSessionId(), agentContext.getUserId());
        Path script;
        try {
            script = workspaceService.resolveAllowedPath(workspaceRoot, workspaceFile.trim());
        } catch (WorkspaceAccessException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_DENIED, e.getMessage(), e);
        }
        if (!script.toAbsolutePath().normalize().startsWith(workspaceRoot)) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_DENIED,
                    "脚本路径不在当前会话 workspace 内");
        }
        if (!Files.isRegularFile(script)) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                    "脚本文件不存在：" + workspaceFile);
        }
        String source;
        try {
            long size = Files.size(script);
            if (size > maxSourceChars() * 4L) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_SOURCE,
                        "脚本文件超过大小上限");
            }
            source = Files.readString(script, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                    "读取脚本失败：" + e.getMessage(), e);
        }
        if (source.length() > maxSourceChars()) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_SOURCE,
                    "脚本超过最大字符数 " + maxSourceChars());
        }
        return source;
    }

    private long resolveTimeout(CodeModeRequest request) {
        long requested = request == null ? 0L : request.timeoutMs();
        return CodeModeRequestValidator.resolveTimeoutMs(
                requested > 0 ? requested : null,
                this.properties.getDefaultTimeoutMs(),
                this.properties.getMaxTimeoutMs());
    }

    private int maxSourceChars() {
        return this.properties.getMaxSourceChars() > 0 ? this.properties.getMaxSourceChars() : 262_144;
    }

    private int maxOutputChars() {
        return this.properties.getMaxOutputChars() > 0 ? this.properties.getMaxOutputChars() : 1_048_576;
    }

    private static CodeModeResult failure(CodeModeErrorCode code,
                                          String message,
                                          CodeModeExecutionBudget budget,
                                          String sourceHash,
                                          CodeModeFailureCollector failures) {
        return failure(code.code(), message, budget, sourceHash, failures);
    }

    private static CodeModeResult failure(String errorCode,
                                          String message,
                                          CodeModeExecutionBudget budget,
                                          String sourceHash,
                                          CodeModeFailureCollector failures) {
        return CodeModeResult.failure(
                errorCode == null ? null : safeCodeOf(errorCode),
                message,
                budget.snapshotLogs(),
                budget.elapsedMs(),
                budget.snapshotProducedFiles(),
                budget.toolCallCount(),
                sourceHash,
                failures == null ? null : failures.snapshot(),
                failures == null ? 0 : failures.count(),
                failures != null && failures.isTruncated());
    }

    private static CodeModeErrorCode safeCodeOf(String code) {
        try {
            return CodeModeErrorCode.valueOf(code);
        } catch (RuntimeException e) {
            return CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR;
        }
    }

    private static void closeQuietly(Context context, boolean cancelIfExecuting) {
        try {
            context.close(cancelIfExecuting);
        } catch (RuntimeException ignore) {
            // 关闭失败也要保证外层清理继续
        }
    }

    /** 堆耗尽会以 guest exception 形式冒泡，消息固定为 {@code Java heap space}。 */
    private static boolean isOutOfMemory(PolyglotException e) {
        String message = e.getMessage();
        return message != null && message.contains("Java heap space");
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder builder = new StringBuilder("sha256:");
            for (byte b : digest.digest(bytes)) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            return "sha256:unavailable";
        }
    }

    private static final class BoundedCharWriter extends Writer {

        private final int maxChars;
        private int writtenChars;

        private BoundedCharWriter(int maxChars) {
            this.maxChars = maxChars;
        }

        @Override
        public void write(char[] chars, int offset, int length) {
            int nextSize = writtenChars + length;
            if (nextSize > maxChars) {
                throw new OutputLimitExceededException();
            }
            writtenChars = nextSize;
        }

        @Override
        public void write(String text, int offset, int length) {
            int nextSize = writtenChars + length;
            if (nextSize > maxChars) {
                throw new OutputLimitExceededException();
            }
            writtenChars = nextSize;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private static final class OutputLimitExceededException extends RuntimeException {
    }
}
