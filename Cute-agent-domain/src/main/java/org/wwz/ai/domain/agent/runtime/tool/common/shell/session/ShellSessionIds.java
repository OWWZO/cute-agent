package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import org.apache.commons.lang3.StringUtils;

import java.util.regex.Pattern;

/**
 * shell session_id 的路径段约束：模型可控输入，绝不允许拼接出跨端点路径。
 */
public final class ShellSessionIds {

    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private ShellSessionIds() {
    }

    public static String requireValid(String sessionId) {
        String value = StringUtils.trimToEmpty(sessionId);
        if (!VALID.matcher(value).matches()) {
            throw new ShellSessionException(
                    "SHELL_SESSION_ID_INVALID",
                    "session_id 只能是 1-64 位字母、数字、下划线或短横线");
        }
        return value;
    }
}
