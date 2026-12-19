package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class ShellInputRequest {
    private String sessionId;
    private String ownerKey;
    private String scopeId;
    private String commandId;
    private String chars;
    private int yieldTimeMs;
    private int maxOutputTokens;
    private Integer cursor;
    private String reason;
}
