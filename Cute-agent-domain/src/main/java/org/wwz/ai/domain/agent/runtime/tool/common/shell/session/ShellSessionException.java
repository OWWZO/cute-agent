package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

public class ShellSessionException extends RuntimeException {
    private final String errorCode;

    public ShellSessionException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
