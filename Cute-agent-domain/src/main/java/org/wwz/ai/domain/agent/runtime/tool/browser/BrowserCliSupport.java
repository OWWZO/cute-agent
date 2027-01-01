package org.wwz.ai.domain.agent.runtime.tool.browser;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.agent.adapter.port.cli.CliResult;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactCaptureCoordinator;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactCapturePlan;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactFailure;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactMaterialization;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactMaterializeCommand;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactMaterializer;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliWorkFolder;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;

import org.wwz.ai.types.agent.config.OpenCliProperties;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 两个浏览器工具共用的 CLI 编排辅助。
 * <p>
 * {@code AgentBrowserTool}（走 AgentBrowserSessionPort 的 CDP 会话）与
 * {@code BrowserTool}（走 BrowserRelayPort 的 relay）后端协议完全不同，
 * 但 argv 解析、产物捕获、viewport 发布、字段构建与缓存目录规则逐字相同。
 * 这些共有部分收敛到此处，两端各自只保留后端接入。
 */
@Slf4j
public final class BrowserCliSupport {

    private static final long DEFAULT_TIMEOUT_FALLBACK_MS = 60_000L;
    private static final long MAX_TIMEOUT_FALLBACK_MS = 180_000L;
    private static final String CLI_FAILED_TEXT = "opencli 执行失败";
    private static final String CLI_FAILED_CODE = "opencli_execution_failed";

    private BrowserCliSupport() {
    }

    /** 超时结果：errorCode 两端一致，文案按工具区分。 */
    public static ToolResultPayload browserTimeout(String message) {
        return ToolResultPayload.failure(message, message, null, "browser_timeout");
    }

    public static long remainingMillis(long budgetMs, long startedNanos) {
        long elapsed = (System.nanoTime() - startedNanos) / 1_000_000L;
        return Math.max(0L, budgetMs - elapsed);
    }

    /** 默认参数表：两个浏览器工具在 opencli 命令面下的 schema 完全一致。 */
    public static Map<String, Object> toParams() {
        return toParams("CLI argv 参数数组。先用 list 查看可用命令，再用 <site> --help 或 <site> <command> --help 查询参数；下载命令必须传入当前任务专属的 --output 目录，并行下载使用不同目录；每项命令行参数分别传入。");
    }

    /** 参数表骨架一致，args 的说明按命令面传入。 */
    public static Map<String, Object> toParams(String argsDescription) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("args", Map.of(
                "type", "array",
                "items", Map.of("type", "string"),
                "description", argsDescription
        ));
        properties.put("timeout_ms", Map.of(
                "type", "integer",
                "description", "超时毫秒，默认 180000"
        ));
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of(ToolCallIntentSchema.FIELD, "args")
        );
    }

    public static void appendArtifacts(Map<String, Object> fields, CliArtifactMaterialization materialization) {
        if (materialization == null) {
            return;
        }
        if (!materialization.getArtifacts().isEmpty()) {
            fields.put("artifacts", materialization.artifactMaps());
        }
        if (!materialization.getFailures().isEmpty()) {
            fields.put("artifact_failures", materialization.failureMaps());
        }
    }

    public static ToolResultPayload captureFailure(CliArtifactCapturePlan plan) {
        CliArtifactCaptureCoordinator.ToolCaptureFailure failure =
                CliArtifactCaptureCoordinator.failure(plan);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("code", failure.code());
        detail.put("message", failure.message());
        return ToolResultPayload.failureFrom(failure.code(), detail);
    }

    /** CLI 非零退出：产物与产物失败仍要带到观察里，否则下载结果会被静默丢弃。 */
    public static ToolResultPayload cliFailure(CliArtifactMaterialization materialization) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("error", CLI_FAILED_TEXT);
        detail.put("error_code", CLI_FAILED_CODE);
        if (materialization != null && !materialization.getArtifacts().isEmpty()) {
            detail.put("artifacts", materialization.artifactMaps());
        }
        if (materialization != null && !materialization.getFailures().isEmpty()) {
            detail.put("artifact_failures", materialization.failureMaps());
        }
        return ToolResultPayload.builder()
                .toolResult(CLI_FAILED_TEXT)
                .llmData(detail)
                .failed(Boolean.TRUE)
                .errorMsg(CLI_FAILED_CODE)
                .build();
    }

    /**
     * 把 capture root 交给 CliArtifactMaterializer；扫描失败降级为 capture 失败而不是抛出。
     *
     * @param commandLabel 产物归属文案，按工具区分（「browser 执行产物」/「agent_browser 执行产物」）
     */
    public static CliArtifactMaterialization materialize(AgentContext agentContext,
                                                         CliArtifactCapturePlan plan,
                                                         Set<String> baseline,
                                                         List<org.wwz.ai.domain.agent.adapter.port.cli.CliArtifact> reported,
                                                         String commandLabel,
                                                         CliWorkFolder workFolder) {
        try {
            // 先回同步拉取的已有文件（改/删），再 diff 登记新产物；
            // 两者都只在 CLI 独立工作夹内做，相对路径即 Home 相对路径。
            java.util.List<CliArtifactFailure> syncFailures =
                    workFolder.syncBackPulled(commandLabel);
            CliArtifactMaterialization materialization =
                    CliArtifactMaterializer.materialize(CliArtifactMaterializeCommand.builder()
                    .agentContext(agentContext)
                    .workspaceRoot(workFolder.rootString())
                    .reportedArtifacts(reported)
                    .commandLabel(commandLabel)
                    .baselineFiles(baseline)
                    .excludedRelativePaths(workFolder.pulledRelativePaths())
                    .outputRoot(plan.getCaptureRoot())
                    .captureRoot(plan.getCaptureRoot())
                    .captureRootAbsolute(plan.getCaptureRootAbsolute())
                    .build());
            if (syncFailures.isEmpty()) {
                return materialization;
            }
            java.util.List<CliArtifactFailure> failures =
                    new java.util.ArrayList<>(syncFailures);
            failures.addAll(materialization.getFailures());
            return CliArtifactMaterialization.builder()
                    .artifacts(materialization.getArtifacts())
                    .failures(failures)
                    .build();
        } catch (RuntimeException e) {
            return CliArtifactMaterialization.builder()
                    .artifacts(List.of())
                    .failures(List.of(CliArtifactFailure.builder()
                            .reason(CliArtifactFailure.CAPTURE_SCAN_FAILED)
                            .message("capture root 扫描失败")
                            .build()))
                    .build();
        }
    }

    /** 发布 viewport：树/URL 走 SSE，截图转 artifact 引用，同时返回模型可见图片块。 */
    public static ImageBlock publishViewport(AgentContext agentContext, String stdout, Map<String, Object> fields) {
        Map<String, Object> payload = extractViewport(stdout);
        if (payload.isEmpty()) {
            return null;
        }
        if (payload.get("tree") != null || payload.get("url") != null) {
            BrowserViewportPublisher.emitTree(agentContext, payload);
            if (payload.get("tree") != null) {
                fields.put("tree", payload.get("tree"));
            }
        }
        Object image = payload.get("imageBase64");
        if (image != null) {
            String rawImage = String.valueOf(image);
            ImageBlock imageBlock = new ImageBlock("image/png", "data:image/png;base64," + rawImage, null);
            String artifactRef = BrowserViewportPublisher.uploadPng(agentContext, rawImage);
            // 兼容调用方可能显式放入的顶层键；payload 中的截图数据不在 fields 顶层。
            fields.remove("imageBase64");
            if (artifactRef != null) {
                fields.put("artifactRef", artifactRef);
                fields.put("message", "Viewport attached as image media; inspect the screenshot, do not fetch artifactRef.");
            } else {
                fields.put("image_upload_failed", Boolean.TRUE);
                fields.put("message", "Viewport screenshot attached as image media; artifact upload failed. "
                        + "Inspect the image media, and rely on tree/url for navigation.");
            }
            return imageBlock;
        }
        return null;
    }

    /**
     * 从 stdout 里裁出 viewport JSON。
     * CLI 可能在 JSON 前后打印日志，因此取第一个 '{' 到最后一个 '}'；
     * data 内的键只补充顶层，不覆盖。
     */
    public static Map<String, Object> extractViewport(String stdout) {
        if (StringUtils.isBlank(stdout)) {
            return Map.of();
        }
        String trimmed = stdout.trim();
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return Map.of();
        }
        String jsonText = trimmed.substring(start, end + 1);
        try {
            JSONObject json = JSON.parseObject(jsonText);
            if (json == null) {
                return Map.of();
            }
            Map<String, Object> fields = new LinkedHashMap<>(json);
            if (json.get("data") instanceof Map<?, ?> nested) {
                for (Map.Entry<?, ?> entry : nested.entrySet()) {
                    if (entry.getKey() != null && !fields.containsKey(String.valueOf(entry.getKey()))) {
                        fields.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
            }
            return fields;
        } catch (RuntimeException e) {
            log.warn("viewport JSON 解析失败，忽略该段输出: text={}",
                    StringUtils.abbreviate(jsonText, 500), e);
            return Map.of();
        }
    }

    public static long resolveTimeout(Object raw, OpenCliProperties properties) {
        long fallback = properties.getDefaultTimeoutMs() <= 0 ? DEFAULT_TIMEOUT_FALLBACK_MS : properties.getDefaultTimeoutMs();
        long max = properties.getMaxTimeoutMs() <= 0 ? MAX_TIMEOUT_FALLBACK_MS : properties.getMaxTimeoutMs();
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value > 0) {
                return Math.min(value, max);
            }
        }
        if (raw instanceof String text && StringUtils.isNumeric(text.trim())) {
            try {
                long value = Long.parseLong(text.trim());
                if (value > 0) {
                    return Math.min(value, max);
                }
            } catch (NumberFormatException ignored) {
                // isNumeric 只校验字符集，超长数字串会超出 long 范围；按未配置处理并回落默认值。
            }
        }
        return Math.min(fallback, max);
    }

    /** 契约声明的超时策略，与 {@link #resolveTimeout} 使用同一组配置。 */
    public static ToolTimeoutPolicy timeoutPolicy(AgentContext context) {
        long fallback = DEFAULT_TIMEOUT_FALLBACK_MS;
        long max = MAX_TIMEOUT_FALLBACK_MS;
        OpenCliProperties properties = context == null || context.getRuntimeDependencies() == null
                ? null
                : context.getRuntimeDependencies().getOpenCliProperties();
        if (properties != null) {
            if (properties.getDefaultTimeoutMs() > 0) {
                fallback = properties.getDefaultTimeoutMs();
            }
            if (properties.getMaxTimeoutMs() > 0) {
                max = properties.getMaxTimeoutMs();
            }
        }
        return ToolTimeoutPolicy.timed(Math.min(fallback, max), max, true);
    }

    public static String resolveCacheDir(OpenCliProperties properties, String userId) {
        String root = StringUtils.trimToNull(properties.getCacheDir());
        if (root == null) {
            root = Path.of(System.getProperty("java.io.tmpdir"), "cute-opencli").toString();
        }
        Path rootPath = Path.of(root).toAbsolutePath().normalize();
        // userId 来自运行时上下文：归一化后必须严格落在 root 之内，否则拒绝，避免 .. 穿越。
        String safeUserId = StringUtils.trimToNull(userId);
        if (safeUserId == null || "unknown".equals(safeUserId)) {
            // 归属不明 fail-closed：不落共享 unknown 缓存桶（FR-012）。
            throw new IllegalArgumentException("userId required for opencli cache dir");
        }
        Path userPath = rootPath.resolve(safeUserId).normalize();
        if (!userPath.startsWith(rootPath) || userPath.equals(rootPath)) {
            throw new IllegalArgumentException("invalid userId for opencli cache dir: " + userId);
        }
        return userPath.toString();
    }

    /**
     * 注入 CLI 缓存相关的环境变量。
     * <p>
     * {@code NODE_COMPILE_CACHE} 让 Node 复用模块编译产物：adapter-host 的入口
     * 依赖约三百个模块，每次冷启动都要重新解析并编译，是 CLI 单次启动的主要成本。
     * 缓存目录与 {@code OPENCLI_CACHE_DIR} 同源，按 userId 隔离。
     * </p>
     */
    public static void applyCacheEnv(Map<String, String> env, OpenCliProperties properties, String userId) {
        if (env == null) {
            return;
        }
        String cacheDir = resolveCacheDir(properties, userId);
        env.put("OPENCLI_CACHE_DIR", cacheDir);
        env.put("NODE_COMPILE_CACHE", Path.of(cacheDir, "node-compile-cache").toString());
    }

    public static List<String> stringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String text)) {
                return List.of();
            }
            values.add(text);
        }
        return values;
    }

    /** CLI 结果转观察字段；cdpWsUrl 非空时对全文脱敏。 */
    public static Map<String, Object> toFields(CliResult result, String cdpWsUrl) {
        Map<String, Object> fields = new LinkedHashMap<>();
        String redactedStderr = redactText(result.getStderr(), cdpWsUrl);
        fields.put("ok", result.isOk());
        fields.put("tool", result.getTool());
        fields.put("exit_code", result.getExitCode());
        fields.put("stdout", redactText(result.getStdout(), cdpWsUrl));
        fields.put("stderr", redactedStderr);
        fields.put("duration_ms", result.getDurationMs());
        fields.put("timed_out", result.isTimedOut());
        fields.put("truncated", result.isTruncated());
        // bsk CLI 失败时在 stderr 追加 `Hint:` / `Retry:` 两行，提升成结构化字段。
        // 必须从脱敏后的 stderr 提取，否则 CDP WebSocket URL 会绕过 toFields 的脱敏泄漏给模型。
        if (!result.isOk()) {
            String hint = stderrLine(redactedStderr, "Hint: ");
            if (hint != null) {
                fields.put("error_hint", hint);
            }
            String retry = stderrLine(redactedStderr, "Retry: ");
            if (retry != null) {
                fields.put("retry", retry);
            }
        }
        return fields;
    }

    /** 取 stderr 中以 {@code prefix} 开头的那一行（去掉前缀），没有则返回 null。 */
    public static String stderrLine(String stderr, String prefix) {
        if (StringUtils.isBlank(stderr)) {
            return null;
        }
        // 流式按行扫描，避免 split("\\R") 为整段 stderr 一次性建出完整数组。
        return stderr.lines()
                .filter(line -> line.startsWith(prefix))
                .map(line -> line.substring(prefix.length()).trim())
                .filter(value -> !value.isEmpty())
                .findFirst()
                .orElse(null);
    }

    public static void redactFields(Map<String, Object> fields, String cdpWsUrl) {
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            entry.setValue(redactValue(entry.getValue(), cdpWsUrl));
        }
    }

    public static Object redactValue(Object value, String cdpWsUrl) {
        if (value instanceof String text) {
            return redactText(text, cdpWsUrl);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> redacted = new LinkedHashMap<>();
            map.forEach((key, nested) -> redacted.put(redactText(String.valueOf(key), cdpWsUrl),
                    redactValue(nested, cdpWsUrl)));
            return redacted;
        }
        if (value instanceof List<?> list) {
            List<Object> redacted = new ArrayList<>(list.size());
            for (Object item : list) {
                redacted.add(redactValue(item, cdpWsUrl));
            }
            return redacted;
        }
        return value;
    }

    public static String redactText(String value, String cdpWsUrl) {
        if (StringUtils.isBlank(value) || StringUtils.isBlank(cdpWsUrl)) {
            return value;
        }
        return value.replace(cdpWsUrl, "[redacted]");
    }
}
