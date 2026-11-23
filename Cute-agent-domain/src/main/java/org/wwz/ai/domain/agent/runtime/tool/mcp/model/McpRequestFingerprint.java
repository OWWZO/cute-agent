package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * MCP InputRequired 的调用快照指纹。
 *
 * <p>指纹只用于恢复前校验同一服务、工具和参数快照，不进入用户可见内容。</p>
 */
public final class McpRequestFingerprint {

    private McpRequestFingerprint() {
    }

    public static String of(String mcpId, String toolName, String argumentsJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String source = StringUtils.defaultString(mcpId) + "|"
                    + StringUtils.defaultString(toolName) + "|"
                    + StringUtils.defaultString(argumentsJson);
            byte[] hash = digest.digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                out.append(String.format("%02x", b));
            }
            return out.toString();
        } catch (Exception e) {
            return Integer.toHexString(Objects.hash(mcpId, toolName, argumentsJson));
        }
    }
}
