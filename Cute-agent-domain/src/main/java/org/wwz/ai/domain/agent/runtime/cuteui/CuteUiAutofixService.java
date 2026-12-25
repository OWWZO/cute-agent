package org.wwz.ai.domain.agent.runtime.cuteui;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;

import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * cute-ui JS 修复：前端给源码与诊断，后端只生成最小 SEARCH/REPLACE 补丁。
 */
@Slf4j
@Component
public class CuteUiAutofixService {

    public static final int MAX_SOURCE_CHARS = 32_768;
    private static final int MAX_DIAGNOSTICS = 8;
    private static final int MAX_FEEDBACK_CHARS = 1_000;
    private static final int MAX_CACHE_ENTRIES = 128;
    private static final long DEFAULT_TIMEOUT_MS = 35_000L;
    private static final ExecutorService TIMEOUT_EXECUTOR =
            Executors.newVirtualThreadPerTaskExecutor();

    private final LlmCompletionPort completionPort;
    private final LlmModelCatalog modelCatalog;
    private final boolean enabled;
    private final long timeoutMs;
    private final Map<String, CuteUiRepairResult> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CuteUiRepairResult> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    @Autowired
    public CuteUiAutofixService(
            LlmCompletionPort completionPort,
            LlmModelCatalog modelCatalog,
            @Value("${autobots.autoagent.cuteui.repair.enabled:false}") boolean enabled) {
        this(completionPort, modelCatalog, enabled, DEFAULT_TIMEOUT_MS);
    }

    public CuteUiAutofixService(
            LlmCompletionPort completionPort,
            LlmModelCatalog modelCatalog,
            boolean enabled,
            long timeoutMs) {
        this.completionPort = completionPort;
        this.modelCatalog = modelCatalog;
        this.enabled = enabled;
        this.timeoutMs = timeoutMs;
    }

    public boolean isAvailable() {
        return enabled;
    }

    public CuteUiRepairResult fixWithIntent(
            String source,
            List<CuteUiDiagnostic> diagnostics,
            String feedback) {
        if (!enabled) {
            return CuteUiRepairResult.disabled();
        }
        String program = StringUtils.defaultString(source).trim();
        if (program.isEmpty()) {
            return CuteUiRepairResult.error("源码为空");
        }
        if (program.length() > MAX_SOURCE_CHARS) {
            return CuteUiRepairResult.error("源码超过 " + MAX_SOURCE_CHARS + " 字符");
        }
        if (completionPort == null || modelCatalog == null) {
            return CuteUiRepairResult.error("模型出站能力未装配");
        }
        LLMSettings settings = resolveSettings();
        if (settings == null) {
            return CuteUiRepairResult.error("模型目录无可用绑定");
        }
        String cacheKey = cacheKey(settings.getModel(), program, diagnostics, feedback);
        CuteUiRepairResult cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        LlmRequest request = LlmRequest.builder()
                .model(settings.getModel())
                .settings(settings)
                .messages(List.of(
                        LlmMessage.builder()
                                .role(RoleType.SYSTEM)
                                .content(CuteUiResources.repairSystemPrompt())
                                .build(),
                        LlmMessage.builder()
                                .role(RoleType.USER)
                                .content(buildUserPrompt(program, diagnostics, feedback))
                                .build()))
                .temperature(0.0)
                .build();

        LlmResponse response;
        try {
            response = completeWithTimeout(request);
        } catch (Exception e) {
            log.warn("cute-ui 修复请求失败: {}", e.getMessage());
            return CuteUiRepairResult.error("请求失败: " + e.getMessage());
        }
        String output = response == null ? null : response.getContent();
        if (StringUtils.isBlank(output)) {
            return CuteUiRepairResult.error("模型返回为空");
        }
        List<CuteUiRepairBlock> blocks = CuteUiSearchReplaceParser.parse(output);
        CuteUiRepairResult result = blocks.isEmpty()
                ? CuteUiRepairResult.empty(settings.getModel())
                : CuteUiRepairResult.ok(blocks, settings.getModel());
        cache.put(cacheKey, result);
        return result;
    }

    private LlmResponse completeWithTimeout(LlmRequest request) {
        Future<LlmResponse> future = TIMEOUT_EXECUTOR.submit(() -> completionPort.complete(request));
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IllegalStateException("修复模型超时(" + timeoutMs + "ms)", e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("修复请求被中断", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(cause.getMessage(), cause);
        }
    }

    String buildUserPrompt(
            String source,
            List<CuteUiDiagnostic> diagnostics,
            String feedback) {
        StringBuilder prompt = new StringBuilder("下面这段 cute-ui JS 无法运行，请给出最小修复。\n\n");
        prompt.append("## 前端诊断\n");
        if (diagnostics == null || diagnostics.isEmpty()) {
            prompt.append("- 无逐条诊断\n");
        } else {
            for (CuteUiDiagnostic diagnostic : diagnostics.subList(0, Math.min(diagnostics.size(), MAX_DIAGNOSTICS))) {
                prompt.append("- ")
                        .append(StringUtils.defaultIfBlank(diagnostic.phase(), "runtime"))
                        .append('/')
                        .append(StringUtils.defaultIfBlank(diagnostic.errorType(), "error"));
                if (diagnostic.line() != null) {
                    prompt.append(" @").append(diagnostic.line()).append(':')
                            .append(diagnostic.column() == null ? 1 : diagnostic.column());
                }
                prompt.append(": ").append(StringUtils.defaultIfBlank(diagnostic.message(), "")).append('\n');
                if (StringUtils.isNotBlank(diagnostic.snippet())) {
                    prompt.append("  代码: ").append(diagnostic.snippet()).append('\n');
                }
                if (StringUtils.isNotBlank(diagnostic.expected())) {
                    prompt.append("  期望: ").append(diagnostic.expected()).append('\n');
                }
            }
        }
        prompt.append("""

                ## 输出要求
                只输出最多 3 个 SEARCH/REPLACE 块，不要解释、不要代码围栏：
                <<<<<<< SEARCH
                原文中唯一且逐字一致的片段
                =======
                修复后的片段
                >>>>>>> REPLACE

                优先修正为禁用 API（useEffect/fetch/定时器/import/Tailwind）、错误组件名、
                props 类型或同步逻辑错误；不要重写整段，不要改变原有界面意图。
                """);
        if (StringUtils.isNotBlank(feedback)) {
            prompt.append("\n## 上一轮失败反馈\n")
                    .append(StringUtils.left(feedback.trim(), MAX_FEEDBACK_CHARS))
                    .append('\n');
        }
        prompt.append("\n## 源码\n").append(source);
        return prompt.toString();
    }

    private LLMSettings resolveSettings() {
        try {
            return modelCatalog.resolve(LlmModelCatalog.DEFAULT_MODEL).orElse(null);
        } catch (Exception e) {
            log.warn("cute-ui 修复解析模型绑定失败: {}", e.getMessage());
            return null;
        }
    }

    private static String cacheKey(
            String model,
            String source,
            List<CuteUiDiagnostic> diagnostics,
            String feedback) {
        StringBuilder material = new StringBuilder()
                .append(model).append('\0')
                .append(source).append('\0')
                .append(StringUtils.defaultString(feedback));
        if (diagnostics != null) {
            for (CuteUiDiagnostic diagnostic : diagnostics) {
                material.append('\0')
                        .append(StringUtils.defaultString(diagnostic.phase()))
                        .append('|').append(StringUtils.defaultString(diagnostic.errorType()))
                        .append('|').append(diagnostic.line())
                        .append('|').append(diagnostic.column())
                        .append('|').append(StringUtils.defaultString(diagnostic.message()))
                        .append('|').append(StringUtils.defaultString(diagnostic.snippet()))
                        .append('|').append(StringUtils.defaultString(diagnostic.expected()));
            }
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
