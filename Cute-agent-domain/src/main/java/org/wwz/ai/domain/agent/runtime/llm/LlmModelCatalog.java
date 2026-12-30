package org.wwz.ai.domain.agent.runtime.llm;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.repository.ILlmModelConfigRepository;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.agent.catalog.model.CatalogModel;
import org.wwz.ai.domain.agent.catalog.model.ResponsesProbePolicy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 把「请求里的 model 引用」解析成可出站的 {@link LLMSettings}。
 * <p>
 * 模型目录语义：
 * <ul>
 *   <li>真相源是 DB（管理台 CRUD），不是 yml</li>
 *   <li>短 TTL 缓存压重复查询；管理写后 {@link #invalidateAll()} 立即失效</li>
 *   <li>key / base 每轮现取，不冻进长生命周期 ChatClient</li>
 * </ul>
 * 未命中 DB 时返回 empty，由调用方决定是否允许兼容配置兜底。
 */
@Slf4j
@Component
public class LlmModelCatalog {

    public static final String DEFAULT_MODEL = "default";
    /** 备用配置重复使用 modelId 时使用的内部行引用，不暴露给用户配置。 */
    public static final String BINDING_REF_PREFIX = "__db_binding__:";

    private final ILlmModelConfigRepository repository;
    private final LlmChatModelResolver chatModelResolver;
    private final long cacheMs;

    /** 不可变快照：列表与时间戳必须成组发布，避免读者看到新时间配旧列表。 */
    private record Snapshot(List<LlmModelBinding> bindings, long fetchedAt, boolean loaded) {
        private static final Snapshot EMPTY = new Snapshot(List.of(), 0L, false);
    }

    private volatile Snapshot snapshot = Snapshot.EMPTY;
    /** 失效代数：加载期间发生 invalidateAll 时，本次结果不得回填缓存。 */
    private final java.util.concurrent.atomic.AtomicLong generation =
            new java.util.concurrent.atomic.AtomicLong();

    public LlmModelCatalog(ILlmModelConfigRepository repository,
                           LlmChatModelResolver chatModelResolver,
                           @Value("${agent.llm.model-cache-ms:60000}") long cacheMs) {
        this.repository = repository;
        this.chatModelResolver = chatModelResolver;
        this.cacheMs = Math.max(0L, cacheMs);
    }

    /**
     * 原始解析入口：同时服务用户引用、备用模型引用和内部 binding 引用（{@code __db_binding__:}）。
     * <p>因此不适用于未经校验的外部输入——用户来源的 modelRef 必须先通过
     * {@link #isUserSelectableModel(String)}。命中 DB 返回 settings；未命中返回 empty。</p>
     *
     * @param modelRef modelId、上游 modelName、内部 binding 引用，或空/default 表示取第一个可用
     */
    public Optional<LLMSettings> resolve(String modelRef) {
        return resolve(modelRef, System.currentTimeMillis());
    }

    /**
     * 返回登录用户可选择的模型目录。备用模型只用于运行时失败重试，不进入用户目录。
     */
    public List<CatalogModel> listUserSelectableModels() {
        List<LlmModelBinding> bindings = loadUsable(System.currentTimeMillis());
        if (bindings.isEmpty()) {
            return List.of();
        }
        Map<String, LlmModelBinding> unique = new LinkedHashMap<>();
        for (LlmModelBinding binding : bindings) {
            if (binding == null || isFallback(binding.getModelUsage())
                    || StringUtils.isBlank(binding.getModelId())) {
                continue;
            }
            unique.putIfAbsent(binding.getModelId().trim(), binding);
        }
        return unique.values().stream()
                .filter(LlmModelCatalog::isResponsesSelectable)
                .map(binding -> CatalogModel.builder()
                        .modelId(binding.getModelId().trim())
                        .modelName(binding.getModelName())
                        .modelType(binding.getModelType())
                        .modelUsage(binding.getModelUsage())
                        .supportsThinking(binding.getSupportsThinking())
                        .supportsImage(binding.getSupportsImage())
                        .contextWindow(binding.getContextWindow())
                        .status(AiClientModelConfig.STATUS_ENABLED)
                        .build())
                .toList();
    }

    /**
     * 校验来自用户请求的显式模型引用。内部 binding row 引用和备用模型不属于公开选择范围。
     */
    public boolean isUserSelectableModel(String modelRef) {
        if (StringUtils.isBlank(modelRef) || DEFAULT_MODEL.equalsIgnoreCase(modelRef.trim())
                || modelRef.trim().startsWith(BINDING_REF_PREFIX)) {
            return false;
        }
        // 必须与 resolve → pick 的优先级共用同一判定：否则 fallback 行 modelId 与 primary 行
        // modelName 同名时，这里放行而 pick 会先命中 fallback，校验与解析结论不一致。
        LlmModelBinding picked = pick(loadUsable(System.currentTimeMillis()), modelRef.trim());
        return picked != null && !isFallback(picked.getModelUsage()) && isResponsesSelectable(picked);
    }

    Optional<LLMSettings> resolve(String modelRef, long nowMs) {
        List<LlmModelBinding> bindings = loadUsable(nowMs);
        if (bindings.isEmpty()) {
            return Optional.empty();
        }
        LlmModelBinding picked = pick(bindings, modelRef);
        if (picked == null) {
            return Optional.empty();
        }
        return Optional.of(toSettings(picked));
    }

    /**
     * 从 MySQL 模型用途标记中解析备用模型。备用模型应将 model_usage 设为 fallback。
     */
    public Optional<String> resolveFallbackModelName(String primaryModel) {
        return resolveFallbackModelNames(primaryModel).stream().findFirst();
    }

    /**
     * 按模型目录顺序解析全部备用模型，主模型本身不会重复加入候选列表。
     *
     * <p>显式标记 {@code model_usage=fallback/backup/备用} 的模型优先；若没有显式备用模型，
     * 或显式备用模型耗尽，则把其余可出站主模型作为最后兜底。对于自动兜底，优先选择
     * 不同 API 连接的模型，避免同一账号的 401/限额故障被原样复制到备援路径。</p>
     */
    public List<String> resolveFallbackModelNames(String primaryModel) {
        List<LlmModelBinding> bindings = loadUsable(System.currentTimeMillis());
        if (bindings.isEmpty()) {
            return Collections.emptyList();
        }
        LlmModelBinding primary = pick(bindings, primaryModel);
        Set<String> fallbackModels = new LinkedHashSet<>();
        addFallbackCandidates(fallbackModels, bindings, primary, true, false);
        addFallbackCandidates(fallbackModels, bindings, primary, false, true);
        addFallbackCandidates(fallbackModels, bindings, primary, false, false);
        return List.copyOf(fallbackModels);
    }

    private static void addFallbackCandidates(Set<String> fallbackModels,
                                              List<LlmModelBinding> bindings,
                                              LlmModelBinding primary,
                                              boolean explicitFallback,
                                              boolean differentApiOnly) {
        for (LlmModelBinding binding : bindings) {
            if (binding == null || sameBinding(binding, primary)) {
                continue;
            }
            if (isFallback(binding.getModelUsage()) != explicitFallback) {
                continue;
            }
            if (differentApiOnly && sameApi(binding, primary)) {
                continue;
            }
            String modelRef = toFallbackReference(binding, bindings);
            if (StringUtils.isNotBlank(modelRef)) {
                fallbackModels.add(modelRef.trim());
            }
        }
    }

    private static boolean sameApi(LlmModelBinding left, LlmModelBinding right) {
        return left != null && right != null
                && StringUtils.isNotBlank(left.getApiId())
                && StringUtils.equals(left.getApiId(), right.getApiId());
    }

    /** 管理台写模型/API 后调用：清绑定缓存 + ChatModel 实例缓存。 */
    public void invalidateAll() {
        // 与 loadUsable 的「检查代数 + 发布」使用同一把锁：先推进代数再清快照，
        // 正在加载的旧结果回来时会被代数检查挡掉。
        synchronized (this) {
            generation.incrementAndGet();
            snapshot = Snapshot.EMPTY;
        }
        chatModelResolver.invalidateAll();
    }

    private List<LlmModelBinding> loadUsable(long nowMs) {
        Snapshot current = snapshot;
        if (current.loaded() && cacheMs > 0 && nowMs - current.fetchedAt() < cacheMs) {
            return current.bindings();
        }
        long loadGeneration = generation.get();
        try {
            List<LlmModelBinding> loaded = repository.listUsable();
            List<LlmModelBinding> copied = loaded == null ? List.of() : List.copyOf(loaded);
            Snapshot next = new Snapshot(copied, nowMs, true);
            synchronized (this) {
                if (generation.get() == loadGeneration) {
                    snapshot = next;
                    return copied;
                }
            }
            // 加载期间管理台已失效：本次结果可能基于旧配置，不能发布；交给下一次调用重读。
            return snapshot.bindings();
        } catch (Exception e) {
            List<LlmModelBinding> cached = current.bindings();
            log.warn("加载可用模型目录失败，沿用缓存或空目录: cachedSize={}", cached.size(), e);
            return cached.isEmpty() ? Collections.emptyList() : cached;
        }
    }

    /**
     * 选模型：id → 上游名；空/default 取第一个。
     * 匹配不上返回 null（不静默回落别的模型）。
     */
    public static LlmModelBinding pick(List<LlmModelBinding> bindings, String modelRef) {
        if (bindings == null || bindings.isEmpty()) {
            return null;
        }
        String id = modelRef == null ? "" : modelRef.trim();
        if (id.isEmpty() || DEFAULT_MODEL.equalsIgnoreCase(id)) {
            for (LlmModelBinding binding : bindings) {
                if (!isFallback(binding.getModelUsage())) {
                    return binding;
                }
            }
            return bindings.get(0);
        }

        if (id.startsWith(BINDING_REF_PREFIX)) {
            Long bindingId = parseBindingId(id);
            if (bindingId == null) {
                return null;
            }
            for (LlmModelBinding binding : bindings) {
                if (Objects.equals(bindingId, binding.getId())) {
                    return binding;
                }
            }
            return null;
        }

        LlmModelBinding fallbackById = null;
        for (LlmModelBinding b : bindings) {
            if (id.equals(b.getModelId())) {
                if (!isFallback(b.getModelUsage())) {
                    return b;
                }
                if (fallbackById == null) {
                    fallbackById = b;
                }
            }
        }
        if (fallbackById != null) {
            return fallbackById;
        }

        LlmModelBinding fallbackByName = null;
        for (LlmModelBinding b : bindings) {
            if (id.equals(b.getModelName())) {
                if (!isFallback(b.getModelUsage())) {
                    return b;
                }
                if (fallbackByName == null) {
                    fallbackByName = b;
                }
            }
        }
        return fallbackByName;
    }

    static boolean isFallback(String modelUsage) {
        if (modelUsage == null) {
            return false;
        }
        String normalized = modelUsage.trim().toLowerCase(Locale.ROOT);
        return "fallback".equals(normalized)
                || "backup".equals(normalized)
                || "备用".equals(normalized)
                || "备用模型".equals(normalized);
    }

    private static String toFallbackReference(LlmModelBinding binding, List<LlmModelBinding> bindings) {
        String modelRef = StringUtils.defaultIfBlank(binding.getModelId(), binding.getModelName());
        if (StringUtils.isBlank(modelRef)) {
            return null;
        }
        if (pick(bindings, modelRef) == binding || binding.getId() == null) {
            return modelRef;
        }
        return BINDING_REF_PREFIX + binding.getId();
    }

    private static boolean sameBinding(LlmModelBinding left, LlmModelBinding right) {
        if (left == null || right == null) {
            return false;
        }
        return left == right
                || (left.getId() != null && Objects.equals(left.getId(), right.getId()));
    }

    private static Long parseBindingId(String modelRef) {
        try {
            return Long.valueOf(modelRef.substring(BINDING_REF_PREFIX.length()));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static LLMSettings toSettings(LlmModelBinding binding) {
        String path = StringUtils.trimToNull(binding.getCompletionsPath());
        String apiMode = StringUtils.defaultIfBlank(binding.getApiMode(), ApiMode.RESPONSES.value());
        return LLMSettings.builder()
                .model(binding.getModelName())
                .baseUrl(StringUtils.trimToEmpty(binding.getBaseUrl()))
                .apiKey(StringUtils.defaultString(binding.getApiKey()))
                .interfaceUrl(path != null ? path : "/chat/completions")
                .apiMode(apiMode)
                .responsesPath(StringUtils.defaultIfBlank(binding.getResponsesPath(), "/responses"))
                .apiId(StringUtils.trimToNull(binding.getApiId()))
                .responsesProbeStatus(StringUtils.trimToNull(binding.getResponsesProbeStatus()))
                .maxTokens(100000)
                .temperature(0.0)
                // 未配置时保留 0，让 RuntimeDependencies 使用 yml/default；不能在这里提前写死默认值，
                // 否则 enrichSamplingFromYml 无法区分“数据库未配置”和“数据库配置为 100000”。
                .maxInputTokens(binding.getContextWindow() != null && binding.getContextWindow() > 0
                        ? binding.getContextWindow()
                        : 0)
                .functionCallType("function_call")
                .supportsImage(binding.getSupportsImage() != null && binding.getSupportsImage() == 1)
                .build();
    }

    private static boolean isResponsesSelectable(LlmModelBinding binding) {
        return binding != null && ResponsesProbePolicy.isSelectable(
                StringUtils.defaultIfBlank(binding.getApiMode(), ApiMode.RESPONSES.value()),
                binding.getResponsesProbeStatus());
    }
}
