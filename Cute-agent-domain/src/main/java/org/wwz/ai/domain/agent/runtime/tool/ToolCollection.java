package org.wwz.ai.domain.agent.runtime.tool;


/**
 * 工具集合类 - 管理可用的工具
 */

import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.annotation.JSONField;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.McpToolNames;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolEntry;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolSource;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCall;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpProgressListener;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 智能体工具集合管理类
 * 核心作用：统一管理智能体可调用的所有工具，包含两类核心工具：
 * 1. 基础工具（BaseTool）：本地实现的工具（如文件解析、计划管理、检索工具）；
 * 2. MCP工具（McpTool）：远程MCP服务提供的工具（通过HTTP调用远程服务）；
 * 附加能力：管理「数字员工」配置，关联工具与数字员工的映射关系，支撑动态工具扩展。
 *
 * 设计特点：
 * - 采用Map存储工具，通过工具名快速索引（O(1)查询效率）；
 * - 封装工具的添加、获取、执行逻辑，对外提供统一的execute入口；
 * - 关联AgentContext上下文，支撑工具执行时的上下文依赖。
 *
 * @author （可补充作者信息）
 * @date （可补充日期）
 */
@Data
@Slf4j
public class ToolCollection {
    private static final int MAX_UNKNOWN_TOOL_CANDIDATES = 3;

    /**
     * 基础工具映射表（核心工具容器）
     * Key：工具名称（唯一标识）；
     * Value：BaseTool子类实例（本地实现的具体工具）；
     * 用途：存储所有本地可执行的基础工具，支持快速查询和调用。
     */
    private Map<String, BaseTool> toolMap;

    /**
     * MCP工具信息映射表（远程工具容器）
     * Key：工具名称（唯一标识，如"remoteSearchTool"、"mcpAnalysisTool"）；
     * Value：McpToolInfo（远程MCP工具的元信息：名称、描述、参数、服务地址）；
     * 用途：存储远程MCP工具的配置信息，执行时通过该信息调用远程服务。
     */
    private Map<String, McpToolInfo> mcpToolMap;

    /**
     * 关联的智能体上下文
     * 用途：工具执行时需要依赖上下文数据（如requestId、文件列表、输出器），
     * 尤其MCP工具调用时需传递上下文完成全链路追踪。
     */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @JSONField(serialize = false, deserialize = false)
    private AgentContext agentContext;

    /**
     * MCP 工具统一执行器。
     * ToolCollection 不是 Spring Bean，因此必须由外部显式注入。
     */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @JSONField(serialize = false, deserialize = false)
    private McpToolExecutor mcpToolExecutor;

    /**
     * 本 collection 的不可变延迟工具目录。不进 tools[] / eager map。
     */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @JSONField(serialize = false, deserialize = false)
    private DeferredToolCatalog deferredToolCatalog;

    /**
     * 当前执行的任务标识
     * 业务说明：
     * - 非并发场景下，每个task执行时会更新该字段，关联当前任务与数字员工；
     * - 与 {@link #digitalEmployees} 成组更新，读写统一走本类的 synchronized 方法，
     *   避免并发 child task 观察到「新任务 + 旧数字员工」的混合态。
     */
    private volatile String currentTask;

    /**
     * 数字员工配置JSON对象
     * 结构示例：{"code_execution": "代码执行专家", "search_tool": "数据分析师"}
     * 用途：存储工具名称与数字员工的映射关系，实现「工具-数字员工」的动态绑定。
     * 与 {@link #currentTask} 成组更新，见上。
     */
    private volatile JSONObject digitalEmployees;

    /**
     * 无参构造方法
     * 初始化工具映射表：默认创建空的HashMap，避免空指针异常。
     */
    public ToolCollection() {
        this.toolMap = new LinkedHashMap<>();
        this.mcpToolMap = new LinkedHashMap<>();
    }

    /**
     * 添加基础工具到集合
     * @param tool 基础工具实例（BaseTool 子类）
     * 说明：工具名称作为Key，重复添加会覆盖原有同名称工具。
     */
    public void addTool(BaseTool tool) {
        toolMap.put(tool.getName(), tool);
    }

    /**
     * 根据工具名称获取基础工具
     * @param name 工具名称（唯一标识）
     * @return BaseTool 基础工具实例：存在则返回，不存在返回null。
     */
    public BaseTool getTool(String name) {
        return toolMap.get(name);
    }

    /**
     * 当前装配的本地工具名快照。
     * <p>只用于 observation 投影器覆盖自检与契约测试；MCP / 延迟工具不在此列，
     * 它们的输出形状在运行时才确定，由 L0 信封剥离兜底。</p>
     */
    public Set<String> toolNames() {
        return toolMap == null ? Set.of() : Set.copyOf(toolMap.keySet());
    }

    /**
     * 添加MCP远程工具到集合
     * @param toolInfo MCP 工具元信息
     * 说明：直接接收完整 McpToolInfo，重复添加时同名工具会被覆盖。
     */
    public void addMcpTool(McpToolInfo toolInfo) {
        if (toolInfo == null || StringUtils.isBlank(toolInfo.getName())) {
            log.warn("requestId:{} addMcpTool skipped, invalid toolInfo: {}",
                    agentContext != null ? agentContext.getRequestId() : "unknown", toolInfo);
            return;
        }
        mcpToolMap.put(toolInfo.getName(), toolInfo);
    }

    /**
     * 根据工具名称获取MCP工具信息
     * @param name 工具名称（唯一标识）
     * @return McpToolInfo MCP工具元信息：存在则返回，不存在返回null。
     */
    public McpToolInfo getMcpTool(String name) {
        return mcpToolMap.get(name);
    }

    /**
     * 统一执行工具，并显式传入本次调用的上下文。
     * <p>
     * context 为空时沿用实例上绑定的 {@code agentContext}，保证后台与测试路径行为不变。
     * {@code name} 为 {@link McpToolNames#TOOL_CALL} 时先由 {@code DeferredToolCall} 解包；
     * 延迟工具被直接调用时返回提示文案而不是执行。
     *
     * @param name      工具名称；也接受 ToolCall 包装（由 DeferredToolCall 解包）
     * @param toolInput 工具输入参数，具体类型由工具约定（如 String / JSONObject）
     * @param context   本次调用上下文，可为 null
     * @return 工具执行结果；基础工具返回其 {@code execute} 结果，MCP 工具返回响应字符串；
     *         延迟工具需经 ToolCall 调用，直接调用时返回提示字符串；白名单拒绝时返回拒绝文案；
     *         未知工具返回结构化失败（{@code UNKNOWN_TOOL}）
     */
    public Object execute(String name, Object toolInput, AgentContext context) {
        return execute(name, toolInput, context, McpProgressListener.NOOP);
    }

    /**
     * 执行工具，并把 MCP 进度回调透传给具体执行器。
     */
    public Object execute(String name,
                          Object toolInput,
                          AgentContext context,
                          McpProgressListener progressListener) {
        AgentContext effective = context != null ? context : agentContext;
        String executionName = resolveExecutionName(name, effective);
        if (McpToolNames.TOOL_CALL.equals(executionName)) {
            DeferredToolCall.Result resolved = DeferredToolCall.resolve(this, toolInput);
            if (!resolved.ok()) {
                return resolved.errorPayload();
            }
            return executeResolved(resolved.name(), resolved.arguments(), effective, progressListener);
        }
        if (deferredToolCatalog != null && deferredToolCatalog.contains(executionName)
                && (mcpToolMap == null || !mcpToolMap.containsKey(executionName))) {
            String hint = "Error: Tool " + executionName + " is deferred. Invoke it via ToolCall "
                    + "(name + arguments), not as a direct function call.";
            log.warn("requestId:{} {}", effective == null ? "unknown" : effective.getRequestId(), hint);
            return hint;
        }
        return executeResolved(executionName, toolInput, effective, progressListener);
    }

    /**
     * 执行已解析的真实工具名（eager 本地 / eager MCP / 延迟本地或 MCP），并显式传入本次调用的上下文。
     * <p>
     * pipeline 解包后走这里，避免再次命中 deferred 拒绝或二次 ToolCall 解包。
     * 无状态工具通过 {@link BaseTool#execute(Object, AgentContext)} 拿到上下文，
     * 不再依赖实例字段绑定；尚未迁移的工具仍回落旧签名，行为不变。
     */
    public Object executeResolved(String name, Object toolInput, AgentContext context) {
        return executeResolved(name, toolInput, context, McpProgressListener.NOOP);
    }

    /**
     * 执行已解析工具，并把 MCP 进度回调透传给 MCP 执行器。
     */
    public Object executeResolved(String name,
                                  Object toolInput,
                                  AgentContext context,
                                  McpProgressListener progressListener) {
        AgentContext effective = context != null ? context : agentContext;
        String executionName = resolveExecutionName(name, effective);
        String deny = denyIfNotWhitelisted(executionName, effective);
        if (deny != null) {
            return deny;
        }
        if (toolMap != null && toolMap.containsKey(executionName)) {
            BaseTool tool = getTool(executionName);
            return tool.execute(toolInput, context);
        }
        McpToolInfo toolInfo = mcpToolMap == null ? null : mcpToolMap.get(executionName);
        if (toolInfo != null) {
            McpToolExecutor executor = mcpToolExecutor;
            if (executor == null) {
                log.error("requestId:{} execute mcp tool {} failed, McpToolExecutor not found",
                        agentContext != null ? agentContext.getRequestId() : "unknown", executionName);
                return "Tool " + executionName + " Error.";
            }
            return executor.callTool(toolInfo, toolInput, currentToolCallId(effective),
                    currentToolItemId(effective), progressListener, effective);
        }
        DeferredToolEntry deferred = deferredToolCatalog == null ? null : deferredToolCatalog.get(executionName);
        if (deferred != null) {
            if (deferred.getSource() == DeferredToolSource.LOCAL) {
                return deferred.getLocalTool().execute(toolInput, context);
            }
            McpToolExecutor executor = mcpToolExecutor;
            if (executor == null) {
                log.error("requestId:{} execute deferred mcp tool {} failed, McpToolExecutor not found",
                        agentContext != null ? agentContext.getRequestId() : "unknown", executionName);
                return "Tool " + executionName + " Error.";
            }
            return executor.callTool(deferred.getMcpToolInfo(), toolInput,
                    currentToolCallId(effective), currentToolItemId(effective), progressListener, effective);
        }
        log.error("Error: Unknown tool {}", name);
        List<String> candidates = unknownToolCandidates(name, effective);
        String message = "Unknown tool: " + name + ". Use only tools registered for this agent.";
        if (!candidates.isEmpty()) {
            message = message + " Did you mean: " + String.join(", ", candidates) + "?";
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "unknown_tool");
        detail.put("tool", name);
        detail.put("errorCode", "UNKNOWN_TOOL");
        detail.put("message", message);
        if (candidates.isEmpty()) {
            detail.put("suggestion", "Retry with a registered tool name from the current tool schema.");
        } else {
            detail.put("candidates", candidates);
            detail.put("suggestion", "Retry with one of the candidates: "
                    + String.join(", ", candidates) + ".");
        }
        return ToolResultPayload.failureFrom(message, detail);
    }

    /** 精确名优先；只有归一化结果能唯一命中已注册工具时才改写。 */
    private String resolveExecutionName(String name, AgentContext effective) {
        if (name == null || isRegisteredToolName(name)) {
            return name;
        }
        String trimmed = name.trim();
        if (isRegisteredToolName(trimmed)) {
            return trimmed;
        }
        String withoutQuestion = stripTrailingQuestionMarks(trimmed);
        if (isRegisteredToolName(withoutQuestion)) {
            return withoutQuestion;
        }
        String lower = withoutQuestion.toLowerCase(Locale.ROOT);
        String snake = toSnakeCase(withoutQuestion);
        String resolved = findUniqueRegisteredNameIgnoringCase(lower, snake);
        if (resolved != null) {
            log.debug("requestId:{} normalized tool name from={} to={}",
                    effective == null ? "unknown" : effective.getRequestId(), name, resolved);
            return resolved;
        }
        return name;
    }

    /** 只去掉末尾误输入的问号，不删除任何分隔符。 */
    private static String stripTrailingQuestionMarks(String name) {
        String result = name;
        while (result.endsWith("?")) {
            result = result.substring(0, result.length() - 1).trim();
        }
        return result;
    }

    /** 多个注册名命中同一候选时视为歧义，不做自动纠正。 */
    private String findUniqueRegisteredNameIgnoringCase(String... lowerCandidates) {
        Set<String> matches = new LinkedHashSet<>();
        for (String registered : registeredToolNames()) {
            if (registered == null) {
                continue;
            }
            String lowerRegistered = registered.toLowerCase(Locale.ROOT);
            for (String candidate : lowerCandidates) {
                if (candidate != null && lowerRegistered.equals(candidate)) {
                    matches.add(registered);
                    break;
                }
            }
        }
        return matches.size() == 1 ? matches.iterator().next() : null;
    }

    /**
     * 把 CamelCase / PascalCase 转成 snake_case，供唯一匹配使用。
     * 已有下划线、连字符和空格保持原样，不做删除。
     */
    private static String toSnakeCase(String value) {
        StringBuilder result = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (!Character.isUpperCase(current)) {
                result.append(current);
                continue;
            }
            boolean previousIsLowerOrDigit = i > 0
                    && (Character.isLowerCase(value.charAt(i - 1))
                    || Character.isDigit(value.charAt(i - 1)));
            boolean previousIsUpper = i > 0 && Character.isUpperCase(value.charAt(i - 1));
            boolean nextIsLower = i + 1 < value.length()
                    && Character.isLowerCase(value.charAt(i + 1));
            if (i > 0 && (previousIsLowerOrDigit || (previousIsUpper && nextIsLower))) {
                result.append('_');
            }
            result.append(Character.toLowerCase(current));
        }
        return result.toString();
    }

    private Set<String> registeredToolNames() {
        Set<String> names = new LinkedHashSet<>();
        if (toolMap != null) {
            names.addAll(toolMap.keySet());
        }
        if (mcpToolMap != null) {
            names.addAll(mcpToolMap.keySet());
        }
        if (deferredToolCatalog != null) {
            for (DeferredToolEntry entry : deferredToolCatalog.listAll()) {
                if (entry != null && entry.getName() != null) {
                    names.add(entry.getName());
                }
            }
        }
        return names;
    }

    private boolean isRegisteredToolName(String name) {
        return (toolMap != null && toolMap.containsKey(name))
                || (mcpToolMap != null && mcpToolMap.containsKey(name))
                || (deferredToolCatalog != null && deferredToolCatalog.contains(name));
    }

    /**
     * 只做保守等价匹配：忽略大小写、下划线、连字符和空格后完全相同。
     * 不做编辑距离猜测，避免把语义不同的工具误报成候选。
     */
    private List<String> unknownToolCandidates(String name, AgentContext context) {
        if (StringUtils.isBlank(name)) {
            return List.of();
        }
        String normalized = normalizeToolName(name);
        List<String> candidates = new ArrayList<>();
        addUnknownToolCandidates(candidates, toolMap == null ? null : toolMap.keySet(), normalized);
        addUnknownToolCandidates(candidates, mcpToolMap == null ? null : mcpToolMap.keySet(), normalized);
        if (context != null && context.getToolDispatchWhitelist() != null
                && !context.getToolDispatchWhitelist().isEmpty()) {
            candidates.removeIf(candidate -> !context.getToolDispatchWhitelist().contains(candidate));
        }
        candidates.sort(String::compareTo);
        return candidates.size() <= MAX_UNKNOWN_TOOL_CANDIDATES
                ? candidates
                : new ArrayList<>(candidates.subList(0, MAX_UNKNOWN_TOOL_CANDIDATES));
    }

    private static void addUnknownToolCandidates(List<String> candidates,
                                                 Set<String> registeredNames,
                                                 String normalized) {
        if (registeredNames == null) {
            return;
        }
        for (String registered : registeredNames) {
            if (registered != null
                    && normalizeToolName(registered).equals(normalized)
                    && !candidates.contains(registered)) {
                candidates.add(registered);
            }
        }
    }

    private static String normalizeToolName(String name) {
        return name.trim().toLowerCase(Locale.ROOT)
                .replace("_", "")
                .replace("-", "")
                .replace(" ", "");
    }

    private static String currentToolCallId(AgentContext context) {
        if (context == null || context.getCurrentToolArtifactSource() == null) {
            return null;
        }
        return context.getCurrentToolArtifactSource().getToolCallId();
    }

    private static String currentToolItemId(AgentContext context) {
        if (context == null || context.getCurrentToolArtifactSource() == null) {
            return null;
        }
        return context.getCurrentToolArtifactSource().getToolItemId();
    }

    /**
     * 白名单必须按「本次调用的有效上下文」判定：子 Agent / LTM fork 传入的可能是
     * 与实例字段不同的受限上下文，读实例字段会让限制失效。
     */
    private String denyIfNotWhitelisted(String name, AgentContext effective) {
        if (effective == null
                || effective.getToolDispatchWhitelist() == null
                || effective.getToolDispatchWhitelist().isEmpty()) {
            return null;
        }
        String toolName = name == null ? "" : name.trim();
        if (effective.getToolDispatchWhitelist().contains(toolName)) {
            return null;
        }
        String deny = "LTM fork denied non-whitelisted tool: " + toolName
                + ". Only curator-allowed tools (memory / skill workspace / bash) may run.";
        log.warn("requestId:{} {}",
                effective.getRequestId() == null ? "unknown" : effective.getRequestId(),
                deny);
        return deny;
    }

    /**
     * 更新数字员工配置
     * @param digitalEmployee 数字员工配置 JSON 对象
     * 说明：若传入null，记录错误日志但保留既有配置，不抛出异常（容错设计，避免阻断流程）。
     */
    public void updateDigitalEmployee(JSONObject digitalEmployee) {
        if (digitalEmployee == null) {
            log.error("requestId:{} setDigitalEmployee: 数字员工配置为null",
                    agentContext == null ? "unknown" : agentContext.getRequestId());
            // 空配置不应把已生效的映射清空，那会打断后续工具的展示归属。
            return;
        }
        setDigitalEmployees(digitalEmployee);
    }

    /**
     * 根据工具名称获取绑定的数字员工名称
     * @param toolName 工具名称（唯一标识）
     * @return String 数字员工名称：
     *         - 工具名称为空/数字员工配置为空：返回null；
     *         - 存在映射关系：返回数字员工名称（如"市场洞察专员"）；
     *         - 无映射关系：返回null。
     */
    public String getDigitalEmployee(String toolName) {
        // 空值校验：工具名称为空直接返回null
        if (StringUtils.isEmpty(toolName)) {
            return null;
        }
        // 单次读入 volatile 字段：判空与取值之间若被并发 restore 置空，会 NPE。
        JSONObject employees = digitalEmployees;
        if (employees == null) {
            return null;
        }
        return (String) employees.get(toolName);
    }

    /**
     * 复制当前任务态快照。
     * 并发 child task 只允许继承父 task 的初始视图，后续修改必须彼此隔离。
     */
    public synchronized TaskScopedStateSnapshot snapshotTaskScopedState() {
        return new TaskScopedStateSnapshot(
                currentTask,
                digitalEmployees == null ? null : JSONFieldCopySupport.copyJsonObject(digitalEmployees)
        );
    }

    /**
     * 恢复一份任务态快照。
     * <p>两个字段必须成组切换：只写其中一个会让并发读取方看到新任务配旧数字员工的混合态。
     * synchronized 保证与 {@link #snapshotTaskScopedState()} 及并发 restore 之间互斥。</p>
     */
    public synchronized void restoreTaskScopedState(TaskScopedStateSnapshot snapshot) {
        if (snapshot == null) {
            currentTask = null;
            digitalEmployees = null;
            return;
        }
        currentTask = snapshot.currentTask();
        digitalEmployees = snapshot.digitalEmployees() == null
                ? null
                : JSONFieldCopySupport.copyJsonObject(snapshot.digitalEmployees());
    }

    @Override
    public String toString() {
        return "ToolCollection(" +
                "toolMap=" + (toolMap != null ? toolMap.keySet() : "null") +
                ", mcpToolMap=" + (mcpToolMap != null ? mcpToolMap.keySet() : "null") +
                ", deferredToolCatalog=" + (deferredToolCatalog != null ? deferredToolCatalog.size() : 0) +
                ", currentTask='" + currentTask + '\'' +
                ')';
    }

    /**
     * task 级运行态快照，仅复制并发路径需要隔离的可变字段。
     */
    public record TaskScopedStateSnapshot(String currentTask, JSONObject digitalEmployees) {
    }

    /**
     * 统一封装 JSON 对象深拷贝，避免到处散落 FastJSON 细节。
     */
    private static final class JSONFieldCopySupport {

        private JSONFieldCopySupport() {
        }

        private static JSONObject copyJsonObject(JSONObject source) {
            if (source == null) {
                return null;
            }
            return JSONObject.parseObject(source.toJSONString());
        }
    }
}
