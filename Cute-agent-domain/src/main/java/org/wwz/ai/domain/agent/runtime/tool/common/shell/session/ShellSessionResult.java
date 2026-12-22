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
    /** buffer 已丢弃中间内容（长输出洪流），前端据此提示"输出不完整"。 */
    private boolean bufferTruncated;
    private boolean timedOut;
    private String backend;
    private boolean pty;
    private String cwd;
    private String errorCode;
    private String syncWarning;
    /** completion/终态已先行、工作区文件同步还在后台 settle。 */
    private boolean syncPending;

    public boolean isTerminal() {
        return "exited".equals(status) || "terminated".equals(status) || "lost".equals(status);
    }

    public boolean isFinished() {
        return isTerminal()
                || ("idle".equals(status) && "done".equals(commandStatus));
    }

    /** 只表示“当前命令已结束”，不包含会话终态；避免调用方把两种语义混读。 */
    public boolean isCommandFinished() {
        return "idle".equals(status) && "done".equals(commandStatus);
    }
}
