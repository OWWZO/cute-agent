package org.wwz.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * MCP客户端配置响应 DTO

 * @description MCP客户端配置响应数据传输对象
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AiClientToolMcpResponseDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 主键ID
     */
    private Long id;

    /**
     * MCP ID
     */
    private String mcpId;

    /**
     * MCP名称
     */
    private String mcpName;

    /**
     * 传输类型(sse/stdio/streamable_http)
     */
    private String transportType;

    /**
     * 传输配置(sse/stdio/streamable_http)
     */
    private String transportConfig;

    /** SHARED | PER_REQUEST | CUSTOM。 */
    private String clientScope;

    /** 必需能力：TOOLS / RESOURCES / PROMPTS / COMPLETIONS。 */
    private java.util.List<String> requiredCapabilities;

    /** 服务失败后的冷却秒数。 */
    private Integer cooldownSeconds;

    /**
     * 请求超时时间(分钟)
     */
    private Integer requestTimeout;

    /**
     * 状态(0:禁用,1:启用)
     */
    private Integer status;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

}
