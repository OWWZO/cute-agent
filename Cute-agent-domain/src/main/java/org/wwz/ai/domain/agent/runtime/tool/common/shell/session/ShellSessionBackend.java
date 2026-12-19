package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

public interface ShellSessionBackend {
    ShellSessionResult start(ShellStartRequest request, AgentContext context);

    ShellSessionResult input(ShellInputRequest request, AgentContext context);

    ShellSessionResult terminate(ShellInputRequest request, AgentContext context);
}
