package org.wwz.ai.infrastructure.mcp.registry;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.model.valobj.AiClientToolMcpVO;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceTemplateInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCapability;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpClientScope;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCompletionResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptArgument;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRuntimeStatus;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolNamePolicy;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolNameRegistry;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRequestFingerprint;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpPromptCatalog;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpProgressListener;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.askuser.McpInput;
import org.wwz.ai.domain.agent.runtime.askuser.UserInputRequiredException;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.infrastructure.adapter.repository.AgentRepository;
import org.wwz.ai.infrastructure.mcp.adapter.RegistryBackedToolCallback;
import org.wwz.ai.infrastructure.mcp.client.McpClientFactory;
import org.wwz.ai.infrastructure.mcp.client.McpClientRuntime;
import org.wwz.ai.infrastructure.mcp.client.McpClientScopeResolver;
import org.wwz.ai.infrastructure.mcp.client.McpProgressRouter;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.UUID;
import reactor.core.publisher.Mono;

/**
 * MCP 统一运行时注册中心。
 * 负责配置加载、客户端预热、工具缓存和统一执行入口。
 */
@Slf4j
@Service
public class McpRegistry implements McpToolExecutor, McpPromptCatalog {

    /**
     * MCP SDK 大量使用 Java record，使用 Jackson 序列化更稳定。
     */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Resource
    private AgentRepository repository;

    @Resource
    private McpClientFactory runtimeFactory;

    @Resource
    private McpCooldownManager cooldownManager;

    @Resource
    private McpCooldownProbeScheduler cooldownProbeScheduler;

    @Resource
    private McpClientScopeResolver clientScopeResolver;

    /**
     * 运行时缓存：key 为 mcpId。
     */
    private final Map<String, McpClientRuntime> runtimeCache = new ConcurrentHashMap<>();

    /**
     * 工具发现结果缓存：key 为 mcpId。
     */
    private final Map<String, List<McpToolInfo>> toolCache = new ConcurrentHashMap<>();

    /**
     * Resource 发现结果缓存：key 为 mcpId。
     */
    private final Map<String, List<McpResourceInfo>> resourceCache = new ConcurrentHashMap<>();

    /**
     * Resource Template 发现结果缓存：key 为 mcpId。
     */
    private final Map<String, List<McpResourceTemplateInfo>> resourceTemplateCache = new ConcurrentHashMap<>();

    /**
     * 是否具备 resources 能力：key 为 mcpId。
     */
    private final Map<String, Boolean> resourceCapabilityCache = new ConcurrentHashMap<>();

    /** 初始化时冻结的能力快照。 */
    private final Map<String, McpCapabilitySnapshot> capabilitySnapshots = new ConcurrentHashMap<>();

    /** 同一服务的 list_changed 刷新去重，避免通知风暴叠加连接。 */
    private final Set<String> pendingServiceRefreshes = ConcurrentHashMap.newKeySet();

    /**
     * fix 策略使用的 ToolCallback 缓存：key 为 mcpId。
     */
    private final Map<String, List<ToolCallback>> toolCallbackCache = new ConcurrentHashMap<>();

    /** 跨 MCP 的工具名唯一性登记；撞名时追加稳定后缀，避免模型侧工具被静默覆盖。 */
    private final McpToolNameRegistry toolNameRegistry = new McpToolNameRegistry();

    /**
     * 全局启用 MCP 的快照。
     */
    private volatile List<String> globalEnabledMcpIds = Collections.emptyList();

    /**
     * 区分「尚未预热」和「已预热但没有启用项」。
     */
    private volatile boolean globalMcpsLoaded;

    /**
     * 预热全局启用的 MCP。
     */
    @Override
    public synchronized void reload() {
        // 全局预热以数据库当前启用集合为准：先同步下线项，再建立新 runtime，最后发布不可变 id 快照。
        List<AiClientToolMcpVO> enabledMcpList = repository.queryEnabledAiClientToolMcpVOList();
        Map<String, AiClientToolMcpVO> mcpMap = enabledMcpList.stream()
                .filter(Objects::nonNull)
                .filter(item -> StringUtils.isNotBlank(item.getMcpId()))
                .collect(Collectors.toMap(
                        AiClientToolMcpVO::getMcpId,
                        item -> item,
                        (left, right) -> left,
                        LinkedHashMap::new
                ));

        syncDisabledMcps(mcpMap.keySet());
        preloadMcps(new ArrayList<>(mcpMap.values()), false);
        globalEnabledMcpIds = List.copyOf(mcpMap.keySet());
        globalMcpsLoaded = true;

        log.info("MCP 全局预热完成，启用数量：{}", globalEnabledMcpIds.size());
    }

    /** 历史启动/刷新命名兼容入口。 */
    public void preloadAllEnabledMcps() {
        reload();
    }

    /**
     * 只刷新一个服务，供 list_changed 和单服务管理操作使用。
     */
    public synchronized void refreshService(String mcpId) {
        if (StringUtils.isBlank(mcpId)) {
            return;
        }
        List<AiClientToolMcpVO> enabledMcpList = repository.queryEnabledAiClientToolMcpVOList();
        AiClientToolMcpVO target = enabledMcpList == null ? null : enabledMcpList.stream()
                .filter(Objects::nonNull)
                .filter(item -> StringUtils.equals(mcpId, item.getMcpId()))
                .findFirst()
                .orElse(null);
        if (target == null) {
            removeService(mcpId);
            return;
        }
        preloadMcps(List.of(target), true);
    }

    /**
     * 获取全局启用 MCP 的工具列表。
     */
    @Override
    public List<McpToolInfo> listGlobalEnabledTools() {
        ensureGlobalMcpsLoaded();
        return listToolsByMcpIds(globalEnabledMcpIds);
    }

    /**
     * 获取指定 MCP 列表上的工具列表。
     */
    @Override
    public List<McpToolInfo> listToolsByMcpIds(List<String> mcpIds) {
        if (mcpIds == null || mcpIds.isEmpty()) {
            return Collections.emptyList();
        }

        ensureMcpsLoaded(mcpIds);

        List<McpToolInfo> toolInfos = new ArrayList<>();
        for (String mcpId : new LinkedHashSet<>(mcpIds)) {
            List<McpToolInfo> oneMcpTools = toolCache.get(mcpId);
            if (oneMcpTools != null && !oneMcpTools.isEmpty()) {
                toolInfos.addAll(oneMcpTools);
            }
        }
        return toolInfos;
    }

    /**
     * 全局启用 MCP 的 resources 列表。
     */
    @Override
    public List<McpResourceInfo> listGlobalEnabledResources() {
        ensureGlobalMcpsLoaded();
        return listResourcesByMcpIds(globalEnabledMcpIds);
    }

    /**
     * 按 mcpId 列表汇总 resources。
     */
    @Override
    public List<McpResourceInfo> listResourcesByMcpIds(List<String> mcpIds) {
        if (mcpIds == null || mcpIds.isEmpty()) {
            return Collections.emptyList();
        }
        ensureMcpsLoaded(mcpIds);
        List<McpResourceInfo> resources = new ArrayList<>();
        for (String mcpId : new LinkedHashSet<>(mcpIds)) {
            List<McpResourceInfo> one = resourceCache.get(mcpId);
            if (one != null && !one.isEmpty()) {
                resources.addAll(one);
            }
        }
        return resources;
    }

    /**
     * 按 mcpId 或 serverKey 过滤 resources；blank 时返回全局。
     */
    @Override
    public List<McpResourceInfo> listResources(String serverOrMcpId) {
        ensureGlobalMcpsLoaded();
        if (StringUtils.isBlank(serverOrMcpId)) {
            return listGlobalEnabledResources();
        }
        String mcpId = resolveMcpId(serverOrMcpId);
        if (StringUtils.isBlank(mcpId)) {
            return Collections.emptyList();
        }
        ensureMcpsLoaded(Collections.singletonList(mcpId));
        List<McpResourceInfo> cached = resourceCache.get(mcpId);
        return cached == null ? Collections.emptyList() : List.copyOf(cached);
    }

    /**
     * 全局启用 MCP 的 resource templates 列表。
     */
    @Override
    public List<McpResourceTemplateInfo> listGlobalEnabledResourceTemplates() {
        ensureGlobalMcpsLoaded();
        List<McpResourceTemplateInfo> templates = new ArrayList<>();
        for (String mcpId : globalEnabledMcpIds) {
            List<McpResourceTemplateInfo> one = resourceTemplateCache.get(mcpId);
            if (one != null && !one.isEmpty()) {
                templates.addAll(one);
            }
        }
        return templates;
    }

    /**
     * 按 mcpId 或 serverKey 过滤 resource templates；blank 时返回全局。
     */
    @Override
    public List<McpResourceTemplateInfo> listResourceTemplates(String serverOrMcpId) {
        ensureGlobalMcpsLoaded();
        if (StringUtils.isBlank(serverOrMcpId)) {
            return listGlobalEnabledResourceTemplates();
        }
        String mcpId = resolveMcpId(serverOrMcpId);
        if (StringUtils.isBlank(mcpId)) {
            return Collections.emptyList();
        }
        ensureMcpsLoaded(Collections.singletonList(mcpId));
        List<McpResourceTemplateInfo> cached = resourceTemplateCache.get(mcpId);
        return cached == null ? Collections.emptyList() : List.copyOf(cached);
    }

    /**
     * 是否至少有一个全局 MCP 声明了 resources 能力或已列出资源。
     */
    @Override
    public boolean hasAnyResources() {
        ensureGlobalMcpsLoaded();
        for (String mcpId : globalEnabledMcpIds) {
            if (Boolean.TRUE.equals(resourceCapabilityCache.get(mcpId))) {
                return true;
            }
            List<McpResourceInfo> resources = resourceCache.get(mcpId);
            if (resources != null && !resources.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<McpPromptInfo> listPrompts(String serverOrMcpId) {
        ensureGlobalMcpsLoaded();
        String mcpId = resolveMcpId(serverOrMcpId);
        if (StringUtils.isBlank(mcpId)) {
            return List.of();
        }
        ensureMcpsLoaded(List.of(mcpId));
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        if (runtime == null) {
            return List.of();
        }
        List<McpPromptInfo> prompts = new ArrayList<>();
        runtime.getLock().lock();
        try {
            String cursor = null;
            do {
                McpSchema.ListPromptsResult result = StringUtils.isBlank(cursor)
                        ? runtime.getSyncClient().listPrompts()
                        : runtime.getSyncClient().listPrompts(cursor);
                if (result == null || result.prompts() == null || result.prompts().isEmpty()) {
                    break;
                }
                for (McpSchema.Prompt prompt : result.prompts()) {
                    prompts.add(toPromptInfo(runtime.getDescriptor(), prompt));
                }
                cursor = result.nextCursor();
            } while (StringUtils.isNotBlank(cursor));
        } finally {
            runtime.getLock().unlock();
        }
        return List.copyOf(prompts);
    }

    @Override
    public McpPromptResult getPrompt(String serverOrMcpId, String name, Map<String, Object> arguments) {
        ensureGlobalMcpsLoaded();
        String mcpId = resolveMcpId(serverOrMcpId);
        ensureMcpsLoaded(List.of(mcpId));
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        if (runtime == null) {
            throw new IllegalStateException("MCP client not available: " + mcpId);
        }
        runtime.getLock().lock();
        try {
            McpSchema.GetPromptResult result = runtime.getSyncClient()
                    .getPrompt(new McpSchema.GetPromptRequest(name, normalizeArguments(arguments)));
            return new McpPromptResult(
                    mcpId,
                    name,
                    result == null ? null : result.description(),
                    writeAsJson(result == null ? List.of() : result.messages()));
        } finally {
            runtime.getLock().unlock();
        }
    }

    @Override
    public McpCompletionResult complete(String serverOrMcpId,
                                        String promptName,
                                        String argumentName,
                                        String value) {
        ensureGlobalMcpsLoaded();
        String mcpId = resolveMcpId(serverOrMcpId);
        ensureMcpsLoaded(List.of(mcpId));
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        if (runtime == null) {
            throw new IllegalStateException("MCP client not available: " + mcpId);
        }
        runtime.getLock().lock();
        try {
            McpSchema.CompleteRequest request = new McpSchema.CompleteRequest(
                    new McpSchema.PromptReference(promptName),
                    new McpSchema.CompleteRequest.CompleteArgument(argumentName, value));
            McpSchema.CompleteResult result = runtime.getSyncClient().completeCompletion(request);
            McpSchema.CompleteResult.CompleteCompletion completion =
                    result == null ? null : result.completion();
            return new McpCompletionResult(
                    completion == null ? List.of() : completion.values(),
                    completion == null ? null : completion.total(),
                    completion == null ? null : completion.hasMore());
        } finally {
            runtime.getLock().unlock();
        }
    }

    @Override
    public McpRuntimeStatus runtimeStatus(String serverOrMcpId) {
        ensureGlobalMcpsLoaded();
        String mcpId = resolveMcpId(serverOrMcpId);
        if (StringUtils.isBlank(mcpId)) {
            return new McpRuntimeStatus(serverOrMcpId, "UNKNOWN", null,
                    List.of(), List.of(), "UNKNOWN_MCP", null, null);
        }
        ensureMcpsLoaded(List.of(mcpId));
        McpCooldownManager.CooldownState cooldown = cooldownManager.state(mcpId);
        if (cooldown != null) {
            return new McpRuntimeStatus(mcpId, "COOLDOWN", null,
                    List.of(), List.of(), cooldown.reasonCode(), cooldown.reason(), cooldown.retryAt());
        }
        McpCapabilitySnapshot snapshot = capabilitySnapshots.get(mcpId);
        return new McpRuntimeStatus(
                mcpId,
                runtimeCache.containsKey(mcpId) ? "ACTIVE" : "INACTIVE",
                snapshot == null ? null : snapshot.negotiatedProtocol(),
                snapshot == null ? List.of() : new ArrayList<>(snapshot.declared()),
                snapshot == null ? List.of() : new ArrayList<>(snapshot.missingRequired()),
                null,
                null,
                null);
    }

    private McpPromptInfo toPromptInfo(McpServerDescriptor descriptor, McpSchema.Prompt prompt) {
        List<McpPromptArgument> arguments = prompt.arguments() == null
                ? List.of()
                : prompt.arguments().stream()
                .map(argument -> new McpPromptArgument(
                        argument.name(), argument.description(), argument.required()))
                .toList();
        return new McpPromptInfo(
                descriptor.getMcpId(),
                descriptor.resolveServerKey(),
                prompt.name(),
                prompt.title(),
                prompt.description(),
                arguments);
    }

    /**
     * 读取单个 resource；server 可为 mcpId 或 serverKey。
     */
    @Override
    public String readResource(String serverOrMcpId, String uri) {
        if (StringUtils.isBlank(serverOrMcpId) || StringUtils.isBlank(uri)) {
            return "Resource read Error. server and uri are required.";
        }
        ensureGlobalMcpsLoaded();
        String mcpId = resolveMcpId(serverOrMcpId);
        if (StringUtils.isBlank(mcpId)) {
            return "Resource read Error. unknown server: " + serverOrMcpId;
        }
        ensureMcpsLoaded(Collections.singletonList(mcpId));
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        if (runtime == null) {
            return "Resource read Error. MCP client not available: " + mcpId;
        }
        try {
            McpSchema.ReadResourceResult result = readResourceWithRuntime(runtime, uri.trim());
            return formatResourceResult(mcpId, uri, result);
        } catch (Exception e) {
            log.error("MCP resource 读取失败: mcpId={}, uri={}, reason={}", mcpId, uri, e.getMessage(), e);
            return "Resource read Error. " + StringUtils.defaultString(e.getMessage());
        }
    }

    /**
     * 将 serverKey / mcpId / 规范化 server 名解析为 mcpId。
     */
    public String resolveMcpId(String serverOrMcpId) {
        if (StringUtils.isBlank(serverOrMcpId)) {
            return null;
        }
        String key = serverOrMcpId.trim();
        if (runtimeCache.containsKey(key)) {
            return key;
        }
        String normalized = McpToolNamePolicy.normalizeSegment(key);
        for (Map.Entry<String, McpClientRuntime> entry : runtimeCache.entrySet()) {
            if (StringUtils.equals(entry.getKey(), key)) {
                return entry.getKey();
            }
            McpServerDescriptor descriptor = entry.getValue() != null ? entry.getValue().getDescriptor() : null;
            if (descriptor == null) {
                continue;
            }
            if (StringUtils.equalsIgnoreCase(descriptor.resolveServerKey(), key)
                    || StringUtils.equalsIgnoreCase(McpToolNamePolicy.normalizeSegment(descriptor.resolveServerKey()), normalized)
                    || StringUtils.equalsIgnoreCase(descriptor.getMcpId(), key)) {
                return entry.getKey();
            }
        }
        // 工具缓存中的 serverKey 也可能匹配
        for (Map.Entry<String, List<McpToolInfo>> entry : toolCache.entrySet()) {
            List<McpToolInfo> tools = entry.getValue();
            if (tools == null) {
                continue;
            }
            for (McpToolInfo tool : tools) {
                if (tool == null) {
                    continue;
                }
                if (StringUtils.equalsIgnoreCase(tool.getServerKey(), key)
                        || StringUtils.equalsIgnoreCase(McpToolNamePolicy.normalizeSegment(tool.getServerKey()), normalized)) {
                    return entry.getKey();
                }
            }
        }
        return null;
    }

    /**
     * 获取 fix 策略可直接复用的 ToolCallback。
     * 这里在运行时缓存里完成工具发现，并统一套上串行锁，避免 stdio 客户端被并发使用。
     */
    public List<ToolCallback> getToolCallbacksByMcpIds(List<String> mcpIds) {
        if (mcpIds == null || mcpIds.isEmpty()) {
            return Collections.emptyList();
        }

        ensureMcpsLoaded(mcpIds);

        List<ToolCallback> callbacks = new ArrayList<>();
        for (String mcpId : new LinkedHashSet<>(mcpIds)) {
            if (StringUtils.isBlank(mcpId)) {
                continue;
            }
            callbacks.addAll(getOrCreateToolCallbacks(mcpId));
        }
        return callbacks;
    }

    /**
     * 统一执行 MCP 工具。
     * {@code toolName} 可为 FQ 名或服务端原始名；wire 调用始终使用原始名。
     */
    @Override
    public ToolResultPayload callTool(String mcpId, String toolName, Object args) {
        return callTool(mcpId, toolName, args, null, McpProgressListener.NOOP);
    }

    @Override
    public ToolResultPayload callTool(String mcpId,
                                      String toolName,
                                      Object args,
                                      McpProgressListener progressListener) {
        return callTool(mcpId, toolName, args, null, progressListener);
    }

    @Override
    public ToolResultPayload callTool(String mcpId,
                                      String toolName,
                                      Object args,
                                      String toolCallId,
                                      McpProgressListener progressListener) {
        return callTool(mcpId, toolName, args, toolCallId, progressListener, null);
    }

    @Override
    public ToolResultPayload callTool(String mcpId,
                                      String toolName,
                                      Object args,
                                      String toolCallId,
                                      McpProgressListener progressListener,
                                      AgentContext context) {
        return callTool(mcpId, toolName, args, toolCallId, null, progressListener, context);
    }

    @Override
    public ToolResultPayload callTool(String mcpId,
                                      String toolName,
                                      Object args,
                                      String toolCallId,
                                      String toolItemId,
                                      McpProgressListener progressListener,
                                      AgentContext context) {
        if (StringUtils.isBlank(mcpId) || StringUtils.isBlank(toolName)) {
            return failure("Tool" + StringUtils.defaultIfBlank(toolName, "Unknown") + " Error.");
        }

        // 懒加载保证按客户端绑定调用时也能工作；真正执行仍复用已缓存的 runtime 和串行锁。
        // 因此调用方不需要持有 MCP 连接，也不能绕过注册中心自行创建客户端。
        ensureMcpsLoaded(Collections.singletonList(mcpId));
        McpCooldownManager.CooldownState cooldown = cooldownManager.state(mcpId);
        if (cooldown != null) {
            return failure("MCP_COOLDOWN: MCP service " + mcpId + " is cooling down; retry after "
                    + cooldown.retryAt());
        }
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        if (runtime == null) {
            log.error("MCP 客户端不存在，无法执行工具: mcpId={}, toolName={}", mcpId, toolName);
            return failure(buildErrorResult(toolName));
        }

        String wireName = resolveWireToolName(mcpId, toolName);
        try {
            McpSchema.CallToolResult result = callToolWithRuntime(
                    runtime, wireName, args, toolCallId, toolItemId, progressListener == null
                            ? McpProgressListener.NOOP : progressListener, context);
            cooldownManager.clear(mcpId);
            cancelCooldownProbe(mcpId);
            return formatToolResult(toolName, runtime.getDescriptor(), result);
        } catch (UserInputRequiredException yield) {
            // 这是「等服务补输入」的控制流信号，不是服务故障：
            // 必须原样上抛给 HITL 卡片，也不能把服务打成冷却。
            throw yield;
        } catch (CancellationException e) {
            // 用户 stop 或运行被取消，与 MCP 服务健康无关。
            log.info("MCP 工具调用已取消: mcpId={}, toolName={}", mcpId, toolName);
            throw e;
        } catch (Exception e) {
            enterCooldown(mcpId, "TOOL_CALL_FAILED", e.getMessage(),
                    runtime.getDescriptor() == null ? null : runtime.getDescriptor().getCooldownSeconds());
            log.error("MCP 工具执行失败: mcpId={}, toolName={}, wireName={}, reason={}",
                    mcpId, toolName, wireName, e.getMessage(), e);
            return failure(buildErrorResult(toolName));
        }
    }

    /** 历史注册中心调用命名兼容入口。 */
    public ToolResultPayload executeTool(String mcpId, String toolName, Object args) {
        return callTool(mcpId, toolName, args);
    }

    /**
     * 恢复现代 MCP 的 InputRequired 调用。
     */
    @Override
    public ToolResultPayload resumeTool(String mcpId,
                                        String toolName,
                                        Object args,
                                        String requestState,
                                        Map<String, Object> inputResponses,
                                        McpProgressListener progressListener) {
        if (StringUtils.isBlank(mcpId) || StringUtils.isBlank(toolName)
                || StringUtils.isBlank(requestState)) {
            return failure("Tool" + StringUtils.defaultIfBlank(toolName, "Unknown")
                    + " Error. MCP InputRequired resume context is incomplete.");
        }
        ensureMcpsLoaded(List.of(mcpId));
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        if (runtime == null || runtime.getModernAsyncClient() == null) {
            return failure("Tool" + toolName + " Error. MCP modern client is not available.");
        }
        McpSchema.CallToolRequest request = new McpSchema.CallToolRequest(
                toolName, normalizeArguments(args));
        try {
            io.modelcontextprotocol.modern.McpSchema.CallToolOutcome outcome =
                    callModernToolOutcome(runtime, request, null, null, requestState,
                            normalizeModernInputResponses(inputResponses), progressListener, null);
            return formatModernToolResult(toolName, runtime.getDescriptor(), outcome);
        } catch (UserInputRequiredException yield) {
            throw yield;
        } catch (Exception e) {
            log.error("MCP InputRequired 恢复失败: mcpId={}, toolName={}, reason={}",
                    mcpId, toolName, e.getMessage(), e);
            return failure(buildErrorResult(toolName, e.getMessage()));
        }
    }

    @Override
    public ToolResultPayload resumeTool(McpInput mcpInput,
                                        Map<String, Object> inputResponses,
                                        McpProgressListener progressListener) {
        if (mcpInput == null
                || StringUtils.isBlank(mcpInput.getMcpId())
                || StringUtils.isBlank(mcpInput.getToolName())
                || StringUtils.isBlank(mcpInput.getToolCallId())
                || StringUtils.isBlank(mcpInput.getArgumentsJson())
                || StringUtils.isBlank(mcpInput.getRequestState())
                || StringUtils.isBlank(mcpInput.getRequestFingerprint())) {
            throw new IllegalStateException("MCP InputRequired resume context is incomplete");
        }
        String actualFingerprint = McpRequestFingerprint.of(
                mcpInput.getMcpId(), mcpInput.getToolName(), mcpInput.getArgumentsJson());
        if (!StringUtils.equals(actualFingerprint, mcpInput.getRequestFingerprint())) {
            throw new IllegalStateException("MCP InputRequired resume context fingerprint mismatch");
        }
        return resumeTool(mcpInput.getMcpId(), mcpInput.getToolName(),
                mcpInput.getArgumentsJson(), mcpInput.getRequestState(),
                inputResponses, progressListener);
    }

    private boolean isModernRuntime(McpClientRuntime runtime) {
        if (runtime == null || runtime.getModernAsyncClient() == null) {
            return false;
        }
        String protocol = runtime.getDescriptor() == null
                ? null : runtime.getDescriptor().getNegotiatedProtocol();
        return StringUtils.containsIgnoreCase(protocol, "MODERN")
                || StringUtils.containsIgnoreCase(protocol, "2026");
    }

    private McpSchema.CallToolResult callModernTool(McpClientRuntime runtime,
                                                     McpSchema.CallToolRequest request,
                                                     String toolCallId,
                                                     String toolItemId,
                                                     String requestState,
                                                     Map<String, Object> inputResponses,
                                                     McpProgressListener progressListener,
                                                     AgentContext context) {
        io.modelcontextprotocol.modern.McpSchema.CallToolOutcome outcome =
                callModernToolOutcome(runtime, request, toolCallId, toolItemId, requestState,
                        inputResponses, progressListener, context);
        if (outcome instanceof io.modelcontextprotocol.modern.McpSchema.CallToolResult result) {
            return toClassicResult(result);
        }
        throw new IllegalStateException("Unexpected MCP modern tool outcome: " + outcome);
    }

    private io.modelcontextprotocol.modern.McpSchema.CallToolOutcome callModernToolOutcome(
            McpClientRuntime runtime,
            McpSchema.CallToolRequest request,
            String toolCallId,
            String toolItemId,
            String requestState,
            Map<String, Object> inputResponses,
            McpProgressListener progressListener,
            AgentContext context) {
        var spec = runtime.getModernAsyncClient().tool(request.name())
                .arguments(request.arguments());
        if (StringUtils.isNotBlank(requestState)) {
            spec = spec.requestState(requestState);
        }
        if (inputResponses != null && !inputResponses.isEmpty()) {
            spec = spec.inputResponses(inputResponses);
        }
        if (progressListener != null && progressListener != McpProgressListener.NOOP) {
            spec = spec.progress(notification -> {
                progressListener.onProgress(new org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpProgressEvent(
                        runtime.getDescriptor() == null ? null : runtime.getDescriptor().getMcpId(),
                        toolCallId,
                        notification.progressToken(),
                        notification.message(),
                        notification.progress(),
                        notification.total(),
                        null,
                        toolItemId));
                return reactor.core.publisher.Mono.empty();
            });
        }
        io.modelcontextprotocol.modern.McpSchema.CallToolOutcome outcome =
                awaitWithCancellation(spec.callOnce(), context, callTimeout(runtime));
        if (outcome instanceof io.modelcontextprotocol.modern.McpSchema.InputRequiredResult required) {
            String effectiveToolCallId = StringUtils.defaultIfBlank(
                    toolCallId, "mcp_" + UUID.randomUUID());
            List<Map<String, Object>> questions = buildModernInputQuestions(required);
            String mcpId = runtime.getDescriptor() == null ? null : runtime.getDescriptor().getMcpId();
            String argumentsJson = writeAsJson(request.arguments());
            McpInput mcpInput = McpInput.builder()
                    .mcpId(mcpId)
                    .toolName(request.name())
                    .toolCallId(effectiveToolCallId)
                    .argumentsJson(argumentsJson)
                    .requestState(required.requestState())
                    .requestFingerprint(McpRequestFingerprint.of(
                            mcpId, request.name(), argumentsJson))
                    .build();
            throw new UserInputRequiredException(
                    questions, effectiveToolCallId, request.name(), mcpInput);
        }
        return outcome;
    }

    static McpSchema.CallToolResult toClassicResult(
            io.modelcontextprotocol.modern.McpSchema.CallToolResult result) {
        if (result == null) {
            return null;
        }
        List<McpSchema.Content> contents = new ArrayList<>();
        if (result.content() != null) {
            for (io.modelcontextprotocol.modern.McpSchema.Content content : result.content()) {
                if (content instanceof io.modelcontextprotocol.modern.McpSchema.TextContent text) {
                    contents.add(new McpSchema.TextContent(StringUtils.defaultString(text.text())));
                } else if (content instanceof io.modelcontextprotocol.modern.McpSchema.ImageContent image) {
                    if (StringUtils.isNotEmpty(image.data()) && StringUtils.isNotEmpty(image.mimeType())) {
                        contents.add(McpSchema.ImageContent.builder(image.data(), image.mimeType()).build());
                    } else {
                        contents.add(new McpSchema.TextContent("[MCP image content omitted: "
                                + StringUtils.defaultIfBlank(image.mimeType(), "unknown") + "]"));
                    }
                } else if (content instanceof io.modelcontextprotocol.modern.McpSchema.AudioContent audio) {
                    if (StringUtils.isNotEmpty(audio.data()) && StringUtils.isNotEmpty(audio.mimeType())) {
                        contents.add(McpSchema.AudioContent.builder(audio.data(), audio.mimeType()).build());
                    } else {
                        contents.add(new McpSchema.TextContent("[MCP audio content omitted: "
                                + StringUtils.defaultIfBlank(audio.mimeType(), "unknown") + "]"));
                    }
                } else if (content instanceof io.modelcontextprotocol.modern.McpSchema.EmbeddedResource embedded) {
                    McpSchema.ResourceContents resource = toClassicResource(embedded.resource());
                    if (resource != null) {
                        contents.add(McpSchema.EmbeddedResource.builder(resource).build());
                    } else {
                        contents.add(new McpSchema.TextContent(McpToolResultFormatter.writePrettyJson(content)));
                    }
                } else if (content instanceof io.modelcontextprotocol.modern.McpSchema.ResourceLink link) {
                    if (StringUtils.isNotEmpty(link.uri()) && StringUtils.isNotEmpty(link.name())) {
                        contents.add(McpSchema.ResourceLink.builder()
                                .uri(link.uri())
                                .name(link.name())
                                .title(link.title())
                                .description(link.description())
                                .mimeType(link.mimeType())
                                .size(link.size())
                                .build());
                    } else {
                        contents.add(new McpSchema.TextContent(McpToolResultFormatter.writePrettyJson(content)));
                    }
                } else {
                    contents.add(new McpSchema.TextContent(McpToolResultFormatter.writePrettyJson(content)));
                }
            }
        }
        return McpSchema.CallToolResult.builder(contents)
                .isError(Boolean.TRUE.equals(result.isError()))
                .structuredContent(result.structuredContent())
                .build();
    }

    private static McpSchema.ResourceContents toClassicResource(
            io.modelcontextprotocol.modern.McpSchema.ResourceContents resource) {
        if (resource instanceof io.modelcontextprotocol.modern.McpSchema.TextResourceContents text) {
            if (StringUtils.isBlank(text.uri()) || text.text() == null) {
                return null;
            }
            McpSchema.TextResourceContents.Builder builder =
                    McpSchema.TextResourceContents.builder(text.uri(), text.text());
            if (text.mimeType() != null) {
                builder.mimeType(text.mimeType());
            }
            return builder.build();
        }
        if (resource instanceof io.modelcontextprotocol.modern.McpSchema.BlobResourceContents blob) {
            if (StringUtils.isBlank(blob.uri()) || blob.blob() == null) {
                return null;
            }
            McpSchema.BlobResourceContents.Builder builder =
                    McpSchema.BlobResourceContents.builder(blob.uri(), blob.blob());
            if (blob.mimeType() != null) {
                builder.mimeType(blob.mimeType());
            }
            return builder.build();
        }
        return null;
    }

    private ToolResultPayload formatModernToolResult(String toolName,
                                                     McpServerDescriptor descriptor,
                                                     io.modelcontextprotocol.modern.McpSchema.CallToolOutcome outcome) {
        if (!(outcome instanceof io.modelcontextprotocol.modern.McpSchema.CallToolResult result)) {
            return failure(buildErrorResult(toolName, "unexpected MCP modern outcome"));
        }
        return formatToolResult(toolName, descriptor, toClassicResult(result));
    }

    private Map<String, Object> normalizeModernInputResponses(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (value instanceof io.modelcontextprotocol.modern.McpSchema.ElicitResult) {
                normalized.put(key, value);
                return;
            }
            if (value instanceof Map<?, ?> mapValue) {
                Map<String, Object> content = new LinkedHashMap<>();
                mapValue.forEach((k, v) -> content.put(String.valueOf(k), v));
                normalized.put(key, io.modelcontextprotocol.modern.McpSchema.ElicitResult.accept(content));
                return;
            }
            String text = value == null ? "" : String.valueOf(value);
            normalized.put(key, "取消".equals(text)
                    ? io.modelcontextprotocol.modern.McpSchema.ElicitResult.cancel()
                    : io.modelcontextprotocol.modern.McpSchema.ElicitResult.accept(Map.of("value", text)));
        });
        return normalized;
    }

    private List<Map<String, Object>> buildModernInputQuestions(
            io.modelcontextprotocol.modern.McpSchema.InputRequiredResult required) {
        List<Map<String, Object>> questions = new ArrayList<>();
        if (required.inputRequests() == null) {
            return questions;
        }
        int index = 0;
        for (Map.Entry<String, io.modelcontextprotocol.modern.McpSchema.InputRequest> entry
                : required.inputRequests().entrySet()) {
            String key = entry.getKey();
            io.modelcontextprotocol.modern.McpSchema.InputRequest request = entry.getValue();
            String message = "MCP 需要补充输入";
            List<Map<String, Object>> options = new ArrayList<>();
            if (request instanceof io.modelcontextprotocol.modern.McpSchema.ElicitInputRequest elicit
                    && elicit.params() instanceof io.modelcontextprotocol.modern.McpSchema.ElicitFormRequest form) {
                message = StringUtils.defaultIfBlank(form.message(), message);
                options.addAll(enumOptions(form.requestedSchema()));
            }
            if (options.size() < 2) {
                options.clear();
                options.add(Map.of("label", "提交", "description", "填写后继续 MCP 工具"));
                options.add(Map.of("label", "取消", "description", "取消本次 MCP 调用"));
            }
            Map<String, Object> question = new LinkedHashMap<>();
            question.put("question", message);
            question.put("header", "MCP 输入");
            question.put("options", options);
            question.put("multiSelect", false);
            question.put("mcpInputKey", key);
            questions.add(question);
            index++;
            if (index >= 4) {
                break;
            }
        }
        return questions;
    }

    private List<Map<String, Object>> enumOptions(Map<String, Object> schema) {
        List<Map<String, Object>> options = new ArrayList<>();
        if (schema == null) {
            return options;
        }
        Object properties = schema.get("properties");
        if (!(properties instanceof Map<?, ?> propertyMap)) {
            return options;
        }
        for (Object property : propertyMap.values()) {
            if (!(property instanceof Map<?, ?> propertySchema)) {
                continue;
            }
            Object values = propertySchema.get("enum");
            if (values instanceof List<?> enumValues) {
                for (Object value : enumValues) {
                    if (value != null) {
                        options.add(Map.of(
                                "label", String.valueOf(value),
                                "description", String.valueOf(value)));
                    }
                }
            }
        }
        return options;
    }

    /**
     * FQ 名 → 服务端原始名；若已是原始名则原样返回。
     */
    private String resolveWireToolName(String mcpId, String toolName) {
        List<McpToolInfo> tools = toolCache.get(mcpId);
        if (tools != null) {
            for (McpToolInfo tool : tools) {
                if (tool == null) {
                    continue;
                }
                if (StringUtils.equals(tool.getName(), toolName)
                        || StringUtils.equals(tool.getOriginalName(), toolName)) {
                    return tool.resolveWireName();
                }
            }
        }
        if (McpToolNamePolicy.isQualifiedName(toolName)) {
            String body = toolName.substring(McpToolNamePolicy.PREFIX.length());
            int idx = body.indexOf(McpToolNamePolicy.SEPARATOR);
            if (idx > 0 && idx < body.length() - McpToolNamePolicy.SEPARATOR.length()) {
                return body.substring(idx + McpToolNamePolicy.SEPARATOR.length());
            }
        }
        return toolName;
    }

    /**
     * 预热并缓存一批 MCP。
     */
    private void preloadMcps(List<AiClientToolMcpVO> mcpList, boolean ignoreCooldown) {
        if (mcpList == null || mcpList.isEmpty()) {
            return;
        }

        for (AiClientToolMcpVO mcpVO : mcpList) {
            if (mcpVO == null || StringUtils.isBlank(mcpVO.getMcpId())) {
                continue;
            }
            if (!ignoreCooldown) {
                McpCooldownManager.CooldownState cooldown = cooldownManager.state(mcpVO.getMcpId());
                if (cooldown != null) {
                    log.debug("MCP 处于冷却期，跳过预热: mcpId={}, retryAt={}",
                            mcpVO.getMcpId(), cooldown.retryAt());
                    continue;
                }
            }

            try {
                McpServerDescriptor descriptor = buildDescriptor(mcpVO);
                McpClientRuntime runtime = runtimeFactory.createRuntime(descriptor);
                List<McpToolInfo> tools = toolNameRegistry.replaceMcp(
                        mcpVO.getMcpId(), discoverTools(runtime));
                ResourceDiscovery resourceDiscovery = discoverResources(runtime);
                List<McpResourceTemplateInfo> resourceTemplates = discoverResourceTemplates(runtime);
                McpCapabilitySnapshot capabilitySnapshot = inspectCapabilities(runtime, tools, resourceDiscovery);
                if (!capabilitySnapshot.active()) {
                    closeRuntimeQuietly(runtime);
                    throw new IllegalStateException("MCP 缺少必需能力: " + capabilitySnapshot.missingRequired());
                }

                // 先替换缓存，再关闭旧连接，避免并发读线程拿到已关闭的客户端。
                McpClientRuntime oldRuntime = runtimeCache.put(mcpVO.getMcpId(), runtime);
                toolCache.put(mcpVO.getMcpId(), tools);
                resourceCache.put(mcpVO.getMcpId(), resourceDiscovery.resources());
                resourceTemplateCache.put(mcpVO.getMcpId(), resourceTemplates);
                resourceCapabilityCache.put(mcpVO.getMcpId(), resourceDiscovery.supported());
                capabilitySnapshots.put(mcpVO.getMcpId(), capabilitySnapshot);
                toolCallbackCache.remove(mcpVO.getMcpId());
                cooldownManager.clear(mcpVO.getMcpId());
                cancelCooldownProbe(mcpVO.getMcpId());

                closeQuietly(oldRuntime, runtime);
                log.info("MCP 预热成功: mcpId={}, toolCount={}, resourceCount={}, resourceTemplateCount={}, resourcesSupported={}",
                        mcpVO.getMcpId(), tools.size(), resourceDiscovery.resources().size(),
                        resourceTemplates.size(), resourceDiscovery.supported());
            } catch (Exception e) {
                enterCooldown(mcpVO.getMcpId(), "CONNECT_FAILED", e.getMessage(), mcpVO.getCooldownSeconds());
                log.error("MCP 预热失败: mcpId={}, reason={}", mcpVO.getMcpId(), e.getMessage(), e);
            }
        }
    }

    /**
     * 基于已初始化客户端发现工具，并缓存为 Cute 可直接消费的 McpToolInfo。
     */
    private List<McpToolInfo> discoverTools(McpClientRuntime runtime) {
        List<McpToolInfo> toolInfos = new ArrayList<>();
        runtime.getLock().lock();
        try {
            // MCP 工具发现支持 cursor 分页；必须在同一把客户端锁内连续拉取，避免复用客户端时交错请求。
            String cursor = null;
            do {
                McpSchema.ListToolsResult listToolsResult = StringUtils.isBlank(cursor)
                        ? runtime.getSyncClient().listTools()
                        : runtime.getSyncClient().listTools(cursor);

                if (listToolsResult == null || listToolsResult.tools() == null || listToolsResult.tools().isEmpty()) {
                    break;
                }

                for (McpSchema.Tool tool : listToolsResult.tools()) {
                    toolInfos.add(toToolInfo(runtime.getDescriptor(), tool));
                }
                cursor = listToolsResult.nextCursor();
            } while (StringUtils.isNotBlank(cursor));
        } finally {
            runtime.getLock().unlock();
        }
        return toolInfos;
    }

    /**
     * 将数据库配置转换为统一的运行时描述对象。
     */
    private McpServerDescriptor buildDescriptor(AiClientToolMcpVO mcpVO) {
        // serverKey 优先可读 mcpName，保证 FQ 工具名稳定且跨重载一致。
        String serverKey = StringUtils.isNotBlank(mcpVO.getMcpName())
                ? McpToolNamePolicy.normalizeSegment(mcpVO.getMcpName())
                : McpToolNamePolicy.normalizeSegment(mcpVO.getMcpId());
        McpServerDescriptor.McpServerDescriptorBuilder builder = McpServerDescriptor.builder()
                .mcpId(mcpVO.getMcpId())
                .serverKey(serverKey)
                .serverName(mcpVO.getMcpName())
                .transportType(mcpVO.getTransportType())
                .requestTimeout(mcpVO.getRequestTimeout())
                .clientScope(McpClientScope.fromValue(mcpVO.getClientScope()))
                .requiredCapabilities(parseRequiredCapabilities(mcpVO.getRequiredCapabilitiesJson()))
                .cooldownSeconds(mcpVO.getCooldownSeconds() == null ? 60 : mcpVO.getCooldownSeconds())
                .listChangeListener(() -> requestServiceRefresh(mcpVO.getMcpId()));

        if (McpServerDescriptor.TRANSPORT_TYPE_SSE.equals(mcpVO.getTransportType())) {
            AiClientToolMcpVO.TransportConfigSse configSse = mcpVO.getTransportConfigSse();
            String baseUri = configSse != null ? configSse.getBaseUri() : "";
            String endpoint = configSse != null ? configSse.getSseEndpoint() : "";
            String serverUrl = buildServerUrl(baseUri, endpoint);
            return builder
                    .serverUrl(serverUrl)
                    .baseUri(baseUri)
                    .endpoint(endpoint)
                    .build();
        }

        if (McpServerDescriptor.TRANSPORT_TYPE_STDIO.equals(mcpVO.getTransportType())) {
            AiClientToolMcpVO.TransportConfigStdio transportConfigStdio = mcpVO.getTransportConfigStdio();
            AiClientToolMcpVO.TransportConfigStdio.Stdio stdio = null;
            if (transportConfigStdio != null && transportConfigStdio.getStdio() != null) {
                stdio = transportConfigStdio.getStdio().get(mcpVO.getMcpName());
                if (stdio == null && transportConfigStdio.getStdio().size() == 1) {
                    stdio = transportConfigStdio.getStdio().values().iterator().next();
                }
            }

            return builder
                    .serverUrl("stdio://" + mcpVO.getMcpId())
                    .command(stdio != null ? stdio.getCommand() : null)
                    .args(stdio != null && stdio.getArgs() != null ? stdio.getArgs() : Collections.emptyList())
                    .env(stdio != null && stdio.getEnv() != null ? stdio.getEnv() : Collections.emptyMap())
                    .build();
        }

        if (McpServerDescriptor.TRANSPORT_TYPE_STREAMABLE_HTTP.equals(mcpVO.getTransportType())) {
            AiClientToolMcpVO.TransportConfigStreamableHttp streamableHttp = mcpVO.getTransportConfigStreamableHttp();
            String baseUri = streamableHttp != null ? streamableHttp.getBaseUri() : "";
            String endpoint = streamableHttp != null ? streamableHttp.getEndpoint() : "/mcp";
            Map<String, String> headers = streamableHttp != null && streamableHttp.getHeaders() != null
                    ? streamableHttp.getHeaders()
                    : Collections.emptyMap();
            Boolean resumableStreams = streamableHttp != null ? streamableHttp.getResumableStreams() : false;
            Boolean openConnectionOnStartup = streamableHttp != null ? streamableHttp.getOpenConnectionOnStartup() : true;
            String serverUrl = buildServerUrl(baseUri, endpoint);
            return builder
                    .serverUrl(serverUrl)
                    .baseUri(baseUri)
                    .endpoint(endpoint)
                    .headers(headers)
                    .resumableStreams(Boolean.TRUE.equals(resumableStreams))
                    .openConnectionOnStartup(!Boolean.FALSE.equals(openConnectionOnStartup))
                    .build();
        }

        return builder
                .serverUrl(mcpVO.getTransportConfig())
                .build();
    }

    /**
     * 拼接完整服务地址，便于日志排查。
     */
    private String buildServerUrl(String baseUri, String endpoint) {
        String safeBaseUri = StringUtils.defaultString(baseUri);
        String safeEndpoint = StringUtils.defaultString(endpoint);
        if (StringUtils.isBlank(safeBaseUri)) {
            return safeEndpoint;
        }
        if (StringUtils.isBlank(safeEndpoint)) {
            return safeBaseUri;
        }
        if (safeBaseUri.endsWith("/") && safeEndpoint.startsWith("/")) {
            return safeBaseUri.substring(0, safeBaseUri.length() - 1) + safeEndpoint;
        }
        if (!safeBaseUri.endsWith("/") && !safeEndpoint.startsWith("/")) {
            return safeBaseUri + "/" + safeEndpoint;
        }
        return safeBaseUri + safeEndpoint;
    }

    /**
     * 清理已经被禁用的 MCP 缓存。
     */
    private void syncDisabledMcps(Set<String> enabledMcpIds) {
        Set<String> staleMcpIds = new LinkedHashSet<>(runtimeCache.keySet());
        staleMcpIds.removeAll(enabledMcpIds);

        for (String staleMcpId : staleMcpIds) {
            removeService(staleMcpId);
        }
    }

    private void removeService(String mcpId) {
        McpClientRuntime staleRuntime = runtimeCache.remove(mcpId);
        toolCache.remove(mcpId);
        resourceCache.remove(mcpId);
        resourceTemplateCache.remove(mcpId);
        resourceCapabilityCache.remove(mcpId);
        capabilitySnapshots.remove(mcpId);
        toolCallbackCache.remove(mcpId);
        cooldownManager.clear(mcpId);
        cancelCooldownProbe(mcpId);
        closeQuietly(staleRuntime, null);
        log.info("MCP 已从缓存移除: mcpId={}", mcpId);
    }

    private void requestServiceRefresh(String mcpId) {
        if (StringUtils.isBlank(mcpId) || !pendingServiceRefreshes.add(mcpId)) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                refreshService(mcpId);
            } catch (Exception e) {
                log.warn("MCP 单服务刷新失败: mcpId={}, reason={}", mcpId, e.getMessage());
            } finally {
                pendingServiceRefreshes.remove(mcpId);
            }
        });
    }

    private void enterCooldown(String mcpId, String reasonCode, String reason, Integer cooldownSeconds) {
        McpCooldownManager.CooldownState state =
                cooldownManager.markFailure(mcpId, reasonCode, reason, cooldownSeconds);
        if (state != null && cooldownProbeScheduler != null) {
            cooldownProbeScheduler.schedule(mcpId, state.retryAt(), () -> probeCooldownService(mcpId));
        }
    }

    private void cancelCooldownProbe(String mcpId) {
        if (cooldownProbeScheduler != null) {
            cooldownProbeScheduler.cancel(mcpId);
        }
    }

    /**
     * 只刷新目标服务。失败时 refreshService 内的 preload 会重新登记冷却与下一次探测。
     */
    private void probeCooldownService(String mcpId) {
        if (StringUtils.isBlank(mcpId)) {
            return;
        }
        log.info("MCP 冷却到期，开始单服务探测: mcpId={}", mcpId);
        try {
            refreshService(mcpId);
        } catch (Exception e) {
            enterCooldown(mcpId, "PROBE_FAILED", e.getMessage(), null);
            log.warn("MCP 冷却探测失败: mcpId={}, reason={}", mcpId, e.getMessage());
        }
    }

    /**
     * 确保全局 MCP 已预热。
     */
    private void ensureGlobalMcpsLoaded() {
        if (!globalMcpsLoaded) {
            preloadAllEnabledMcps();
        }
    }

    /**
     * 确保指定 MCP 已完成预热。
     */
    private void ensureMcpsLoaded(List<String> mcpIds) {
        if (mcpIds == null || mcpIds.isEmpty()) {
            return;
        }
        List<String> missingIds = mcpIds.stream()
                .filter(StringUtils::isNotBlank)
                .filter(mcpId -> !runtimeCache.containsKey(mcpId) || !toolCache.containsKey(mcpId))
                .distinct()
                .toList();

        List<String> retryableMissingIds = missingIds.stream()
                .filter(mcpId -> cooldownManager.state(mcpId) == null)
                .toList();
        if (!retryableMissingIds.isEmpty()) {
            // 当前注册中心以全量配置预热作为刷新边界，避免只加载部分 MCP 导致全局快照不一致。
            preloadAllEnabledMcps();
        }
    }

    /**
     * 将 SDK 工具定义转成内部统一工具描述（FQ 名 + 原始名）。
     */
    private McpToolInfo toToolInfo(McpServerDescriptor descriptor, McpSchema.Tool tool) {
        String parameters = tool.inputSchema() == null ? "{}" : writeAsJson(tool.inputSchema());
        String originalName = tool.name();
        String serverKey = descriptor.resolveServerKey();
        String qualifiedName = McpToolNamePolicy.buildQualifiedName(serverKey, originalName);
        Map<String, Object> meta = tool.meta();
        boolean alwaysLoad = meta != null && isTruthy(meta.get("anthropic/alwaysLoad"));
        String searchHint = meta == null || meta.get("anthropic/searchHint") == null
                ? null
                : String.valueOf(meta.get("anthropic/searchHint"));
        Boolean readOnly = null;
        Boolean destructive = null;
        if (tool.annotations() != null) {
            readOnly = tool.annotations().readOnlyHint();
            destructive = tool.annotations().destructiveHint();
        }
        String desc = StringUtils.defaultIfBlank(tool.description(), tool.title());
        if (StringUtils.isBlank(desc)) {
            desc = originalName + " (MCP)";
        } else {
            desc = desc + " [" + serverKey + " MCP]";
        }
        return McpToolInfo.builder()
                .mcpId(descriptor.getMcpId())
                .name(qualifiedName)
                .originalName(originalName)
                .desc(desc)
                .parameters(parameters)
                .transportType(descriptor.getTransportType())
                .serverKey(serverKey)
                .serverName(StringUtils.defaultIfBlank(descriptor.getServerName(), serverKey))
                .alwaysLoad(alwaysLoad)
                .searchHint(searchHint)
                .readOnlyHint(readOnly)
                .destructiveHint(destructive)
                .build();
    }

    /**
     * 发现 resources；能力探测失败时降级为空列表，不阻断工具预热。
     */
    private ResourceDiscovery discoverResources(McpClientRuntime runtime) {
        boolean supported = false;
        try {
            McpSchema.ServerCapabilities capabilities = runtime.getSyncClient().getServerCapabilities();
            supported = capabilities != null && capabilities.resources() != null;
        } catch (Exception e) {
            log.debug("读取 MCP resources 能力失败: mcpId={}, reason={}",
                    runtime.getDescriptor() != null ? runtime.getDescriptor().getMcpId() : "unknown",
                    e.getMessage());
        }

        List<McpResourceInfo> resources = new ArrayList<>();
        runtime.getLock().lock();
        try {
            String cursor = null;
            do {
                McpSchema.ListResourcesResult listResult = StringUtils.isBlank(cursor)
                        ? runtime.getSyncClient().listResources()
                        : runtime.getSyncClient().listResources(cursor);
                if (listResult == null || listResult.resources() == null || listResult.resources().isEmpty()) {
                    break;
                }
                supported = true;
                for (McpSchema.Resource resource : listResult.resources()) {
                    resources.add(toResourceInfo(runtime.getDescriptor(), resource));
                }
                cursor = listResult.nextCursor();
            } while (StringUtils.isNotBlank(cursor));
        } catch (Exception e) {
            log.debug("MCP resources/list 失败（已忽略）: mcpId={}, reason={}",
                    runtime.getDescriptor() != null ? runtime.getDescriptor().getMcpId() : "unknown",
                    e.getMessage());
        } finally {
            runtime.getLock().unlock();
        }
        return new ResourceDiscovery(supported, List.copyOf(resources));
    }

    /**
     * 发现 resource URI 模板；服务未声明 resources 或未实现模板方法时降级为空列表。
     */
    private List<McpResourceTemplateInfo> discoverResourceTemplates(McpClientRuntime runtime) {
        String mcpId = runtime.getDescriptor() != null ? runtime.getDescriptor().getMcpId() : "unknown";
        try {
            McpSchema.ServerCapabilities capabilities = runtime.getSyncClient().getServerCapabilities();
            if (capabilities == null || capabilities.resources() == null) {
                return List.of();
            }
        } catch (Exception e) {
            log.debug("读取 MCP resources 能力失败，跳过 templates 发现: mcpId={}, reason={}", mcpId, e.getMessage());
            return List.of();
        }

        Set<McpResourceTemplateInfo> templates = new LinkedHashSet<>();
        Set<String> seenCursors = new LinkedHashSet<>();
        int pages = 0;
        runtime.getLock().lock();
        try {
            String cursor = null;
            do {
                if (++pages > 100) {
                    log.debug("MCP resources/templates/list 分页超过保护上限，停止拉取: mcpId={}", mcpId);
                    break;
                }
                McpSchema.ListResourceTemplatesResult result = StringUtils.isBlank(cursor)
                        ? runtime.getSyncClient().listResourceTemplates()
                        : runtime.getSyncClient().listResourceTemplates(cursor);
                if (result == null || result.resourceTemplates() == null || result.resourceTemplates().isEmpty()) {
                    break;
                }
                for (McpSchema.ResourceTemplate template : result.resourceTemplates()) {
                    if (template != null) {
                        templates.add(toResourceTemplateInfo(runtime.getDescriptor(), template));
                    }
                }
                String nextCursor = result.nextCursor();
                if (StringUtils.isBlank(nextCursor)) {
                    break;
                }
                if (!seenCursors.add(nextCursor)) {
                    log.debug("MCP resources/templates/list 返回重复 cursor，停止拉取: mcpId={}, cursor={}",
                            mcpId, nextCursor);
                    break;
                }
                cursor = nextCursor;
            } while (true);
        } catch (Exception e) {
            log.debug("MCP resources/templates/list 失败（已忽略）: mcpId={}, reason={}", mcpId, e.getMessage());
            return List.of();
        } finally {
            runtime.getLock().unlock();
        }
        return List.copyOf(templates);
    }

    private McpCapabilitySnapshot inspectCapabilities(McpClientRuntime runtime,
                                                       List<McpToolInfo> tools,
                                                       ResourceDiscovery resources) {
        Set<McpCapability> declared = new LinkedHashSet<>();
        try {
            McpSchema.ServerCapabilities capabilities = runtime.getSyncClient().getServerCapabilities();
            if (capabilities != null) {
                if (capabilities.tools() != null) {
                    declared.add(McpCapability.TOOLS);
                }
                if (capabilities.resources() != null || resources.supported()) {
                    declared.add(McpCapability.RESOURCES);
                }
                if (capabilities.prompts() != null) {
                    declared.add(McpCapability.PROMPTS);
                }
                if (capabilities.completions() != null) {
                    declared.add(McpCapability.COMPLETIONS);
                }
            }
        } catch (Exception e) {
            log.debug("读取 MCP 能力快照失败: mcpId={}, reason={}",
                    runtime.getDescriptor() == null ? "unknown" : runtime.getDescriptor().getMcpId(),
                    e.getMessage());
        }
        if (tools != null && !tools.isEmpty()) {
            declared.add(McpCapability.TOOLS);
        }
        List<McpCapability> required = runtime.getDescriptor() == null
                ? List.of()
                : runtime.getDescriptor().getRequiredCapabilities();
        Set<McpCapability> missing = required == null
                ? Set.of()
                : required.stream()
                .filter(capability -> !declared.contains(capability))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        String mcpId = runtime.getDescriptor() == null ? "unknown" : runtime.getDescriptor().getMcpId();
        String negotiatedProtocol = runtime.getDescriptor() == null
                || StringUtils.isBlank(runtime.getDescriptor().getNegotiatedProtocol())
                ? "AUTO"
                : runtime.getDescriptor().getNegotiatedProtocol();
        return new McpCapabilitySnapshot(mcpId, negotiatedProtocol, declared, missing);
    }

    private List<McpCapability> parseRequiredCapabilities(String json) {
        if (StringUtils.isBlank(json)) {
            return List.of();
        }
        List<String> values = JSON.parseArray(json, String.class);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(StringUtils::isNotBlank)
                .map(McpCapability::fromValue)
                .distinct()
                .toList();
    }

    private McpResourceInfo toResourceInfo(McpServerDescriptor descriptor, McpSchema.Resource resource) {
        return McpResourceInfo.builder()
                .mcpId(descriptor.getMcpId())
                .serverKey(descriptor.resolveServerKey())
                .uri(resource.uri())
                .name(resource.name())
                .title(resource.title())
                .description(resource.description())
                .mimeType(resource.mimeType())
                .size(resource.size())
                .build();
    }

    private McpResourceTemplateInfo toResourceTemplateInfo(McpServerDescriptor descriptor,
                                                           McpSchema.ResourceTemplate template) {
        return McpResourceTemplateInfo.builder()
                .mcpId(descriptor.getMcpId())
                .serverKey(descriptor.resolveServerKey())
                .uriTemplate(template.uriTemplate())
                .name(template.name())
                .title(template.title())
                .description(template.description())
                .mimeType(template.mimeType())
                .build();
    }

    private McpSchema.ReadResourceResult readResourceWithRuntime(McpClientRuntime runtime, String uri) {
        McpSchema.ReadResourceRequest request = new McpSchema.ReadResourceRequest(uri);
        if (usesTransientRuntime(runtime)) {
            McpClientRuntime transientRuntime = runtimeFactory.createRuntime(copyDescriptor(runtime.getDescriptor()));
            try {
                return transientRuntime.getSyncClient().readResource(request);
            } finally {
                closeRuntimeQuietly(transientRuntime);
            }
        }
        runtime.getLock().lock();
        try {
            return runtime.getSyncClient().readResource(request);
        } finally {
            runtime.getLock().unlock();
        }
    }

    private String formatResourceResult(String mcpId, String uri, McpSchema.ReadResourceResult result) {
        if (result == null || result.contents() == null || result.contents().isEmpty()) {
            return "Resource empty: " + uri;
        }
        StringBuilder text = new StringBuilder();
        for (McpSchema.ResourceContents content : result.contents()) {
            if (content instanceof McpSchema.TextResourceContents textContent) {
                if (text.length() > 0) {
                    text.append(System.lineSeparator());
                }
                if (StringUtils.isNotBlank(textContent.text())) {
                    text.append(textContent.text());
                }
            } else if (content instanceof McpSchema.BlobResourceContents blobContent) {
                if (text.length() > 0) {
                    text.append(System.lineSeparator());
                }
                int blobLen = blobContent.blob() == null ? 0 : blobContent.blob().length();
                text.append("[blob resource uri=")
                        .append(StringUtils.defaultIfBlank(blobContent.uri(), uri))
                        .append(", mimeType=")
                        .append(StringUtils.defaultString(blobContent.mimeType()))
                        .append(", base64Length=")
                        .append(blobLen)
                        .append(", mcpId=")
                        .append(mcpId)
                        .append(']');
            } else if (content != null) {
                if (text.length() > 0) {
                    text.append(System.lineSeparator());
                }
                text.append(writeAsJson(content));
            }
        }
        return text.length() == 0 ? writeAsJson(result) : text.toString();
    }

    private static boolean isTruthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        return "true".equals(text) || "1".equals(text) || "yes".equals(text);
    }

    private record ResourceDiscovery(boolean supported, List<McpResourceInfo> resources) {
    }

    /**
     * 按 mcpId 懒加载并缓存 ToolCallback。
     */
    private List<ToolCallback> getOrCreateToolCallbacks(String mcpId) {
        return toolCallbackCache.computeIfAbsent(mcpId, this::buildToolCallbacks);
    }

    /**
     * 基于共享运行时生成一次性 ToolCallback，并在执行期统一复用。
     * 这样可以避免 SyncMcpToolCallbackProvider 在每次请求时重复 listTools。
     */
    private List<ToolCallback> buildToolCallbacks(String mcpId) {
        McpClientRuntime runtime = runtimeCache.get(mcpId);
        List<McpToolInfo> toolInfos = toolCache.get(mcpId);
        if (runtime == null || runtime.getDescriptor() == null || toolInfos == null || toolInfos.isEmpty()) {
            return Collections.emptyList();
        }

        List<ToolCallback> callbacks = new ArrayList<>(toolInfos.size());
        for (McpToolInfo toolInfo : toolInfos) {
            callbacks.add(new RegistryBackedToolCallback(this, toolInfo));
        }
        return List.copyOf(callbacks);
    }

    /**
     * 根据传输协议选择调用策略。
     * SSE和Stream 继续复用共享客户端；STDIO 每次创建临时运行时，用完即关，避免长连接 transport 状态失效。
     */
    private McpSchema.CallToolResult callToolWithRuntime(McpClientRuntime runtime,
                                                          String toolName,
                                                          Object args,
                                                          String toolCallId,
                                                         String toolItemId,
                                                          McpProgressListener progressListener,
                                                          AgentContext context) {
        McpSchema.CallToolRequest request = new McpSchema.CallToolRequest(toolName, normalizeArguments(args));
        if (usesTransientRuntime(runtime)) {
            return callToolWithTransientRuntime(runtime.getDescriptor(), request, toolCallId, toolItemId,
                    progressListener, context);
        }
        return callToolWithSharedRuntime(runtime, request, toolCallId, toolItemId, progressListener, context);
    }

    /**
     * 共享运行时调用，适用于 SSE 等可稳定复用的连接。
     */
    private McpSchema.CallToolResult callToolWithSharedRuntime(McpClientRuntime runtime,
                                                               McpSchema.CallToolRequest request,
                                                               String toolCallId,
                                                               String toolItemId,
                                                               McpProgressListener progressListener,
                                                               AgentContext context) {
        if (isModernRuntime(runtime)) {
            return callModernTool(runtime, request, toolCallId, toolItemId, null, Map.of(), progressListener, context);
        }
        McpProgressListener listener = progressListener == null
                ? McpProgressListener.NOOP : progressListener;
        if (listener != McpProgressListener.NOOP
                && runtime.getAsyncClient() != null
                && runtime.getProgressRouter() != null) {
            Object progressToken = "cute-" + UUID.randomUUID();
            try (McpProgressRouter.Registration ignored = runtime.getProgressRouter().register(
                    progressToken,
                    runtime.getDescriptor() == null ? null : runtime.getDescriptor().getMcpId(),
                    StringUtils.defaultIfBlank(toolCallId, "mcp_" + UUID.randomUUID()), toolItemId,
                    listener)) {
                McpSchema.CallToolRequest asyncRequest = McpSchema.CallToolRequest.builder()
                        .name(request.name())
                        .arguments(request.arguments())
                        .progressToken(progressToken)
                        .build();
                return awaitWithCancellation(
                        runtime.getAsyncClient().callTool(asyncRequest),
                        context,
                        callTimeout(runtime));
            }
        }
        runtime.getLock().lock();
        try {
            return runtime.getSyncClient().callTool(request);
        } finally {
            runtime.getLock().unlock();
        }
    }

    /**
     * STDIO 运行时调用采用短生命周期策略，避免 transport 复用后内部调度器失效。
     */
    private McpSchema.CallToolResult callToolWithTransientRuntime(McpServerDescriptor descriptor,
                                                                  McpSchema.CallToolRequest request,
                                                                  String toolCallId,
                                                                  String toolItemId,
                                                                  McpProgressListener progressListener,
                                                                  AgentContext context) {
        McpClientRuntime transientRuntime = runtimeFactory.createRuntime(copyDescriptor(descriptor));
        try {
            return callToolWithSharedRuntime(transientRuntime, request, toolCallId, toolItemId,
                    progressListener, context);
        } finally {
            // STDIO 的临时客户端无论工具成功、返回业务错误还是抛异常都要关闭，避免子进程和管道泄漏。
            closeRuntimeQuietly(transientRuntime);
        }
    }

    private Duration callTimeout(McpClientRuntime runtime) {
        int seconds = runtime != null && runtime.getDescriptor() != null
                && runtime.getDescriptor().getRequestTimeout() != null
                ? runtime.getDescriptor().getRequestTimeout()
                : 180;
        return Duration.ofSeconds(Math.max(1, seconds));
    }

    /**
     * 异步 MCP 请求必须挂到 run abort：用户 stop 时取消 Future，避免迟到结果继续写工具卡。
     */
    private <T> T awaitWithCancellation(Mono<T> mono, AgentContext context, Duration timeout) {
        if (mono == null) {
            return null;
        }
        CompletableFuture<T> future = mono.toFuture();
        Runnable unregister = context == null
                ? () -> {
                }
                : context.registerRunAbort(() -> future.cancel(true));
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("MCP call interrupted");
        } catch (CancellationException e) {
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(cause.getMessage(), cause);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IllegalStateException("MCP call timed out", e);
        } finally {
            unregister.run();
        }
    }

    /**
     * 判断是否为 stdio 运行时。
     */
    private boolean isStdioRuntime(McpClientRuntime runtime) {
        return runtime != null
                && runtime.getDescriptor() != null
                && StringUtils.equals(runtime.getDescriptor().getTransportType(), McpServerDescriptor.TRANSPORT_TYPE_STDIO);
    }

    private boolean usesTransientRuntime(McpClientRuntime runtime) {
        return isStdioRuntime(runtime)
                || runtime != null && clientScopeResolver.requiresTransientRuntime(runtime.getDescriptor());
    }

    /**
     * 复制服务描述，避免临时运行时污染共享配置对象。
     */
    private McpServerDescriptor copyDescriptor(McpServerDescriptor descriptor) {
        return McpServerDescriptor.builder()
                .mcpId(descriptor.getMcpId())
                .serverUrl(descriptor.getServerUrl())
                .transportType(descriptor.getTransportType())
                .serverKey(descriptor.getServerKey())
                .serverName(descriptor.getServerName())
                .baseUri(descriptor.getBaseUri())
                .endpoint(descriptor.getEndpoint())
                .requestTimeout(descriptor.getRequestTimeout())
                .clientScope(descriptor.getClientScope())
                .requiredCapabilities(descriptor.getRequiredCapabilities() == null
                        ? Collections.emptyList()
                        : new ArrayList<>(descriptor.getRequiredCapabilities()))
                .cooldownSeconds(descriptor.getCooldownSeconds())
                .negotiatedProtocol(descriptor.getNegotiatedProtocol())
                .command(descriptor.getCommand())
                .args(descriptor.getArgs() == null ? Collections.emptyList() : new ArrayList<>(descriptor.getArgs()))
                .env(descriptor.getEnv() == null ? Collections.emptyMap() : new LinkedHashMap<>(descriptor.getEnv()))
                .headers(descriptor.getHeaders() == null ? Collections.emptyMap() : new LinkedHashMap<>(descriptor.getHeaders()))
                .resumableStreams(Boolean.TRUE.equals(descriptor.getResumableStreams()))
                .openConnectionOnStartup(!Boolean.FALSE.equals(descriptor.getOpenConnectionOnStartup()))
                .build();
    }

    /**
     * 规范化工具参数，统一转换成 Map 结构。
     */
    private Map<String, Object> normalizeArguments(Object args) {
        if (args == null) {
            return Collections.emptyMap();
        }
        if (args instanceof Map<?, ?> mapArgs) {
            return JSON.parseObject(JSON.toJSONString(mapArgs), new TypeReference<Map<String, Object>>() {
            });
        }
        if (args instanceof String str && JSON.isValidObject(str)) {
            return JSON.parseObject(str, new TypeReference<Map<String, Object>>() {
            });
        }
        return JSON.parseObject(JSON.toJSONString(args), new TypeReference<Map<String, Object>>() {
        });
    }

    /**
     * 将 MCP 返回结果转换为工具执行载体：模型侧保留完整内容块，展示侧保留文本。
     */
    private ToolResultPayload formatToolResult(String toolName,
                                               McpServerDescriptor descriptor,
                                               McpSchema.CallToolResult result) {
        if (result == null) {
            log.error("MCP 工具执行返回空结果: mcpId={}, toolName={}", descriptor.getMcpId(), toolName);
            return failure(buildErrorResult(toolName));
        }
        if (Boolean.TRUE.equals(result.isError())) {
            log.error("MCP 工具返回错误结果: mcpId={}, toolName={}, result={}",
                    descriptor.getMcpId(), toolName, writeAsJson(result));
        }
        return McpToolResultFormatter.format(toolName, result);
    }

    private static ToolResultPayload failure(String message) {
        return ToolResultPayload.failure(message, message, null, message);
    }

    /**
     * 统一生成兼容老链路的错误返回。
     */
    private String buildErrorResult(String toolName) {
        return buildErrorResult(toolName, "");
    }

    /**
     * 生成兼容老链路的错误串，同时保留更明确的报错细节。
     */
    private String buildErrorResult(String toolName, String errorDetail) {
        if (StringUtils.isBlank(errorDetail)) {
            return "Tool" + toolName + " Error.";
        }
        return "Tool" + toolName + " Error. " + errorDetail;
    }

    /**
     * 统一的 JSON 序列化兜底。
     */
    private String writeAsJson(Object value) {
        if (value == null) {
            return "null";
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            log.warn("MCP 对象序列化失败，降级使用 toString: type={}, reason={}",
                    value.getClass().getName(), e.getMessage());
            return String.valueOf(value);
        }
    }

    /**
     * 安静关闭旧运行时，避免刷新时泄漏连接。
     */
    private void closeQuietly(McpClientRuntime oldRuntime, McpClientRuntime newRuntime) {
        if (oldRuntime == null || oldRuntime == newRuntime) {
            return;
        }
        closeRuntimeQuietly(oldRuntime);
    }

    /**
     * 安静关闭运行时。
     */
    private void closeRuntimeQuietly(McpClientRuntime runtime) {
        if (runtime == null) {
            return;
        }
        // 统一由 runtime 自己释放：订阅 + MODERN transport + 三个客户端，避免遗漏。
        runtime.release();
    }
}
