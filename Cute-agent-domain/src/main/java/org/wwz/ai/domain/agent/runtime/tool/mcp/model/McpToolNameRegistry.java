package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具 FQ 名注册表：保证跨 server 汇总后的模型可见工具名唯一。
 *
 * <p>归一化后的片段可能撞名（例如同一 server 下 {@code a__b} 与 {@code a_b}，
 * 或两个 server 名归一化后相同）。撞名时后来者追加 {@code -<8 位 hash>}，
 * 原始 serverKey / originalToolName 仍保留在 {@link McpToolInfo} 里，wire 调用不受影响。</p>
 */
public final class McpToolNameRegistry {

    public record Assignment(String qualifiedName, String mcpId,
                             String serverKey, String originalToolName) {
    }

    private final Map<String, Assignment> byQualifiedName = new LinkedHashMap<>();
    private final Map<String, List<String>> namesByMcpId = new HashMap<>();

    /**
     * 替换某个 MCP 的全部工具名登记，返回带唯一 FQ 名的新工具列表。
     * 旧名字先释放，避免 MCP 重载后自身残留冲突。
     */
    public synchronized List<McpToolInfo> replaceMcp(String mcpId, List<McpToolInfo> tools) {
        unregister(mcpId);
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        List<McpToolInfo> resolved = new ArrayList<>(tools.size());
        for (McpToolInfo tool : tools) {
            if (tool == null) {
                continue;
            }
            String serverKey = tool.getServerKey();
            String originalName = tool.getOriginalName() == null || tool.getOriginalName().isBlank()
                    ? tool.getName()
                    : tool.getOriginalName();
            String qualifiedName = register(mcpId, serverKey, originalName);
            resolved.add(tool.toBuilder().name(qualifiedName).build());
        }
        return List.copyOf(resolved);
    }

    /** 为单个工具登记并返回唯一 FQ 名。同一身份重复登记保持幂等。 */
    public synchronized String register(String mcpId, String serverKey, String originalToolName) {
        String base = McpToolNamePolicy.buildQualifiedName(serverKey, originalToolName);
        Assignment existing = byQualifiedName.get(base);
        if (existing == null) {
            record(base, mcpId, serverKey, originalToolName);
            return base;
        }
        if (existing.mcpId().equals(mcpId)
                && existing.serverKey().equals(serverKey)
                && existing.originalToolName().equals(originalToolName)) {
            return base;
        }
        String suffix = "-" + McpToolNamePolicy.shortHash(
                String.valueOf(mcpId) + "|" + String.valueOf(serverKey) + "|" + originalToolName, 8);
        String candidate = base + suffix;
        int attempt = 2;
        while (byQualifiedName.containsKey(candidate)) {
            candidate = base + suffix + "-" + attempt++;
        }
        record(candidate, mcpId, serverKey, originalToolName);
        return candidate;
    }

    public synchronized void unregister(String mcpId) {
        List<String> names = namesByMcpId.remove(mcpId);
        if (names == null) {
            return;
        }
        for (String name : names) {
            Assignment assignment = byQualifiedName.get(name);
            if (assignment != null && assignment.mcpId().equals(mcpId)) {
                byQualifiedName.remove(name);
            }
        }
    }

    public synchronized Map<String, Assignment> snapshot() {
        return Map.copyOf(byQualifiedName);
    }

    private void record(String qualifiedName, String mcpId, String serverKey, String originalToolName) {
        byQualifiedName.put(qualifiedName, new Assignment(qualifiedName, mcpId, serverKey, originalToolName));
        namesByMcpId.computeIfAbsent(mcpId, ignored -> new ArrayList<>()).add(qualifiedName);
    }
}
