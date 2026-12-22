package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolEntry;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.util.ToolSchemaNormalizer;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工具契约解析与默认值补齐。
 *
 * <p>工具只声明自己关心的字段，其余由本类按兼容默认值补齐；未声明的 MCP / 动态工具
 * 也能拿到一份保守契约。所有运行时消费方都应通过这里拿契约，而不是直接调用
 * {@link BaseTool#contract(AgentContext)}。</p>
 */
@Slf4j
public final class ToolContractRegistry {

    /**
     * 仅用于“只有工具名、拿不到工具实例”的兼容路径（如预算单测、旧调用方）。
     * 工具实例存在时，以工具声明的契约为准。
     */
    private static final Map<String, Integer> LEGACY_NAME_CAPS = Map.of(
            "workspace_grep", 20_000,
            "workspace_read", 262_144,
            "workspace_write", 100_000,
            "workspace_edit", 100_000,
            "workspace_glob", 100_000,
            "workspace_list", 20_000,
            "web_search", 20_000
    );

    private ToolContractRegistry() {
    }

    /** 未声明契约时生成兼容默认值。 */
    public static ToolContract defaultsFor(BaseTool tool, AgentContext context) {
        return resolve(tool, context);
    }

    /** 解析工具实例的完整契约。 */
    public static ToolContract resolve(BaseTool tool, AgentContext context) {
        if (tool == null) {
            return null;
        }
        return merge(tool, safeContract(tool, context), context);
    }

    /** 按工具名解析契约：本地工具、MCP 工具、延迟工具，最后回退到保守默认值。 */
    public static ToolContract resolve(String toolName, AgentContext context) {
        if (StringUtils.isBlank(toolName)) {
            return synthesize("", "", Map.of());
        }
        toolName = ToolNameAliases.canonicalize(toolName);
        BaseTool local = findLocalTool(toolName, context);
        if (local != null) {
            return resolve(local, context);
        }
        ToolCollection collection = context == null ? null : context.getToolCollection();
        if (collection != null) {
            McpToolInfo mcp = collection.getMcpTool(toolName);
            if (mcp != null) {
                return synthesize(mcp.getName(), mcp.getDesc(),
                        ToolSchemaNormalizer.normalizeSchemaAsMap(mcp.getParameters(), mcp.getName()));
            }
            DeferredToolCatalog catalog = collection.getDeferredToolCatalog();
            if (catalog != null) {
                DeferredToolEntry entry = catalog.get(toolName);
                if (entry != null) {
                    if (entry.getLocalTool() != null) {
                        return resolve(entry.getLocalTool(), context);
                    }
                    if (entry.getMcpToolInfo() != null) {
                        McpToolInfo info = entry.getMcpToolInfo();
                        return synthesize(info.getName(), info.getDesc(),
                                ToolSchemaNormalizer.normalizeSchemaAsMap(info.getParameters(), info.getName()));
                    }
                }
            }
        }
        return synthesize(toolName, "", Map.of());
    }

    /**
     * 只解析结果预算的热路径：不构造描述与参数 schema，避免每次工具结果都重算动态文本。
     */
    public static ToolResultBudgetPolicy resolveResultBudget(String toolName, AgentContext context) {
        if (StringUtils.isBlank(toolName)) {
            return mergeBudget("", null);
        }
        toolName = ToolNameAliases.canonicalize(toolName);
        BaseTool local = findLocalTool(toolName, context);
        if (local == null) {
            return mergeBudget(toolName, null);
        }
        ToolContract declared = safeContract(local, context);
        return mergeBudget(toolName, declared == null ? null : declared.getResultBudget());
    }

    /**
     * 只解析输出 schema 的路径：无声明时返回空 Map（表示不校验）。
     */
    public static Map<String, Object> resolveOutputSchema(String toolName, AgentContext context) {
        if (StringUtils.isBlank(toolName)) {
            return Map.of();
        }
        toolName = ToolNameAliases.canonicalize(toolName);
        BaseTool local = findLocalTool(toolName, context);
        if (local == null) {
            return Map.of();
        }
        ToolContract declared = safeContract(local, context);
        if (declared == null || declared.getOutputSchema() == null || declared.getOutputSchema().isEmpty()) {
            return Map.of();
        }
        return immutableCopy(declared.getOutputSchema());
    }

    /**
     * 解析一次工具调用需要的入参规则：schema、旧参数别名与可选的语义校验器。
     *
     * <p>只对本地工具生效：MCP / 未知工具的入参由远端或调用方负责，
     * 这里返回空规则，避免把供应商 schema 的方言当成我们的契约。</p>
     */
    public static ToolInputRules resolveInputRules(String toolName, AgentContext context) {
        if (StringUtils.isBlank(toolName)) {
            return ToolInputRules.empty();
        }
        toolName = ToolNameAliases.canonicalize(toolName);
        BaseTool local = findLocalTool(toolName, context);
        if (local == null) {
            return ToolInputRules.empty();
        }
        ToolContract declared = safeContract(local, context);
        Map<String, Object> schema = declared != null && declared.getInputSchema() != null
                && !declared.getInputSchema().isEmpty()
                ? immutableCopy(declared.getInputSchema())
                : paramsOf(local, context);
        Map<String, String> aliases = declared == null || declared.getAliases() == null
                ? Map.of()
                : immutableAliases(declared.getAliases());
        return new ToolInputRules(schema, aliases,
                declared == null ? null : declared.getInputValidator());
    }

    private static BaseTool findLocalTool(String toolName, AgentContext context) {
        ToolCollection collection = context == null ? null : context.getToolCollection();
        if (collection == null) {
            return null;
        }
        String canonicalName = ToolNameAliases.canonicalize(toolName);
        BaseTool local = collection.getTool(canonicalName);
        if (local != null) {
            return local;
        }
        DeferredToolCatalog catalog = collection.getDeferredToolCatalog();
        DeferredToolEntry entry = catalog == null ? null : catalog.get(canonicalName);
        return entry == null ? null : entry.getLocalTool();
    }

    private static ToolContract safeContract(BaseTool tool, AgentContext context) {
        try {
            return tool.contract(context);
        } catch (Exception e) {
            log.warn("tool contract declaration failed, fallback to defaults: tool={}", safeName(tool), e);
            return null;
        }
    }

    private static ToolContract merge(BaseTool tool, ToolContract declared, AgentContext context) {
        ToolMetadata declaredMetadata = declared == null ? null : declared.getMetadata();
        String name = StringUtils.defaultIfBlank(
                declaredMetadata == null ? null : declaredMetadata.getName(),
                tool.getName());
        String description = declaredMetadata != null && StringUtils.isNotBlank(declaredMetadata.getDescription())
                ? declaredMetadata.getDescription()
                : descriptionOf(tool, context);
        ToolMetadata metadata = ToolMetadata.builder()
                .name(name)
                .description(description)
                .readOnly(declaredMetadata != null && declaredMetadata.isReadOnly())
                .destructive(declaredMetadata != null && declaredMetadata.isDestructive())
                .concurrentSafe(declaredMetadata != null && declaredMetadata.isConcurrentSafe())
                .allowedInPlanMode(declaredMetadata == null ? null : declaredMetadata.getAllowedInPlanMode())
                .build();

        Map<String, Object> inputSchema = declared != null && declared.getInputSchema() != null
                && !declared.getInputSchema().isEmpty()
                ? immutableCopy(declared.getInputSchema())
                : paramsOf(tool, context);
        Map<String, Object> outputSchema = declared == null || declared.getOutputSchema() == null
                ? Map.of()
                : immutableCopy(declared.getOutputSchema());

        ToolPermissionPolicy permission = mergePermission(
                name, metadata, declared == null ? null : declared.getPermission());
        ToolResultBudgetPolicy budget = mergeBudget(
                name, declared == null ? null : declared.getResultBudget());
        ToolTimeoutPolicy timeout = declared != null && declared.getTimeout() != null
                ? declared.getTimeout()
                : ToolTimeoutPolicy.none();
        ToolCancellationPolicy cancellation = declared != null && declared.getCancellation() != null
                ? declared.getCancellation()
                : ToolCancellationPolicy.unsupported();
        ToolTracePolicy trace = declared != null && declared.getTrace() != null
                ? declared.getTrace()
                : ToolTracePolicy.defaults();

        return ToolContract.builder()
                .metadata(metadata)
                .inputSchema(inputSchema)
                .outputSchema(outputSchema)
                .aliases(declared == null || declared.getAliases() == null
                        ? Map.of()
                        : immutableAliases(declared.getAliases()))
                .inputValidator(declared == null ? null : declared.getInputValidator())
                .strict(declared != null && declared.isStrict())
                .permission(permission)
                .resultBudget(budget)
                .timeout(timeout)
                .cancellation(cancellation)
                .trace(trace)
                .build();
    }

    private static ToolPermissionPolicy mergePermission(String name,
                                                        ToolMetadata metadata,
                                                        ToolPermissionPolicy declared) {
        ToolRiskLevel riskLevel = declared != null && declared.getRiskLevel() != null
                ? declared.getRiskLevel()
                : metadata.isDestructive() ? ToolRiskLevel.HIGH
                : metadata.isReadOnly() ? ToolRiskLevel.LOW
                : ToolRiskLevel.MEDIUM;
        ToolSideEffectScope scope = declared != null && declared.getSideEffectScope() != null
                ? declared.getSideEffectScope()
                : metadata.isReadOnly() ? ToolSideEffectScope.NONE : ToolSideEffectScope.WORKSPACE;
        return ToolPermissionPolicy.builder()
                .permission(declared != null && StringUtils.isNotBlank(declared.getPermission())
                        ? declared.getPermission()
                        : "tool:" + name)
                .reason(declared == null || declared.getReason() == null ? "" : declared.getReason())
                .riskLevel(riskLevel)
                .sideEffectScope(scope)
                .needsApproval(declared != null && declared.isNeedsApproval())
                .alwaysAsk(declared != null && declared.isAlwaysAsk())
                .build();
    }

    private static ToolResultBudgetPolicy mergeBudget(String name, ToolResultBudgetPolicy declared) {
        if (declared == null) {
            return ToolResultBudgetPolicy.builder()
                    .maxInlineBytes(defaultCapForName(name))
                    .maxModelBytes(defaultCapForName(name))
                    .build();
        }
        int cap = declared.getMaxModelBytes() > 0 ? declared.getMaxModelBytes() : defaultCapForName(name);
        int inline = declared.getMaxInlineBytes() > 0 ? declared.getMaxInlineBytes() : cap;
        int preview = declared.getPreviewChars() > 0
                ? declared.getPreviewChars()
                : ToolResultBudgetPolicy.DEFAULT_PREVIEW_CHARS;
        return declared.toBuilder()
                .maxInlineBytes(inline)
                .maxModelBytes(cap)
                .previewChars(preview)
                .build();
    }

    private static int defaultCapForName(String name) {
        return LEGACY_NAME_CAPS.getOrDefault(
                ToolNameAliases.canonicalize(name), ToolResultBudgetPolicy.DEFAULT_MAX_BYTES);
    }

    private static ToolContract synthesize(String name, String description, Map<String, Object> inputSchema) {
        ToolMetadata metadata = ToolMetadata.builder()
                .name(name == null ? "" : name)
                .description(description == null ? "" : description)
                .readOnly(false)
                .destructive(false)
                .concurrentSafe(false)
                .allowedInPlanMode(null)
                .build();
        int cap = defaultCapForName(metadata.getName());
        return ToolContract.builder()
                .metadata(metadata)
                .inputSchema(immutableCopy(inputSchema))
                .outputSchema(Map.of())
                .strict(false)
                .permission(ToolPermissionPolicy.builder()
                        .permission("tool:" + metadata.getName())
                        .reason("")
                        .riskLevel(ToolRiskLevel.MEDIUM)
                        .sideEffectScope(ToolSideEffectScope.WORKSPACE)
                        .needsApproval(false)
                        .alwaysAsk(false)
                        .build())
                .resultBudget(ToolResultBudgetPolicy.builder()
                        .maxInlineBytes(cap)
                        .maxModelBytes(cap)
                        .build())
                .timeout(ToolTimeoutPolicy.none())
                .cancellation(ToolCancellationPolicy.unsupported())
                .trace(ToolTracePolicy.defaults())
                .build();
    }

    private static String descriptionOf(BaseTool tool, AgentContext context) {
        try {
            String contextual = tool.getDescription(context);
            if (StringUtils.isNotBlank(contextual)) {
                return contextual;
            }
        } catch (Exception e) {
            log.debug("tool contextual description failed: tool={}, reason={}", safeName(tool), e.getMessage());
        }
        try {
            return StringUtils.defaultString(tool.getDescription());
        } catch (Exception e) {
            log.debug("tool description failed: tool={}, reason={}", safeName(tool), e.getMessage());
            return "";
        }
    }

    private static Map<String, Object> paramsOf(BaseTool tool, AgentContext context) {
        try {
            Map<String, Object> contextual = tool.toParams(context);
            if (contextual != null && !contextual.isEmpty()) {
                return immutableCopy(contextual);
            }
        } catch (Exception e) {
            log.debug("tool contextual params failed: tool={}, reason={}", safeName(tool), e.getMessage());
        }
        try {
            return immutableCopy(tool.toParams());
        } catch (Exception e) {
            log.debug("tool params failed: tool={}, reason={}", safeName(tool), e.getMessage());
            return Map.of();
        }
    }

    private static Map<String, Object> immutableCopy(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static Map<String, String> immutableAliases(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static String safeName(BaseTool tool) {
        try {
            return tool.getName();
        } catch (Exception ignored) {
            return tool.getClass().getSimpleName();
        }
    }
}
