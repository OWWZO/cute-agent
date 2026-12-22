package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class ShellStartRequest {
    private String clientRequestId;
    /** Java 预生成：start 在途被停止时能先 terminate 到这个会话。 */
    private String sessionId;
    private String ownerKey;
    private String scopeId;
    private String command;
    private String cwd;
    private String workspaceRoot;
    private String skillLibraryRoot;
    private List<String> disabledSkillNames;
    private boolean tty;
    private int yieldTimeMs;
    private int maxOutputTokens;
    private int timeoutSec;
}
