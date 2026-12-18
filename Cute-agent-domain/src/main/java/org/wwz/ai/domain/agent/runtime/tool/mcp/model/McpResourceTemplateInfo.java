package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * MCP Resource Template 元数据（resources/templates/list）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class McpResourceTemplateInfo {

    private String mcpId;

    /** 展示用 server 标识（与工具 FQ 名 server 段一致）。 */
    private String serverKey;

    private String uriTemplate;

    private String name;

    private String title;

    private String description;

    private String mimeType;
}
