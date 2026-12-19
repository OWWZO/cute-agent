package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class ShellSessionResult {
    private String sessionId;
    private String commandId;
    private String status;
    private String commandStatus;
    private String output;
    private int cursor;
    private Integer exitCode;
    private Integer commandExitCode;
    private boolean truncated;
    private boolean timedOut;
    private String backend;
    private boolean pty;
    private String cwd;
    private String errorCode;
    private String syncWarning;

    public boolean isTerminal() {
        return "exited".equals(status) || "terminated".equals(status) || "lost".equals(status);
    }

    public boolean isFinished() {
        return isTerminal()
                || ("idle".equals(status) && "done".equals(commandStatus));
    }
}
