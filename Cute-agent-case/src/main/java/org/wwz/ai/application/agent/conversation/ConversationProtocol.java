package org.wwz.ai.application.agent.conversation;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;

/**
 * 会话行协议版本。主版本相同才兼容；次版本只做向后兼容扩展。
 */
public final class ConversationProtocol {

    public static final int MAJOR = 2;
    public static final String VERSION = ConversationRow.PROTOCOL_VERSION;

    private ConversationProtocol() {
    }

    /**
     * 缺省版本按当前版本处理，兼容旧服务端/旧客户端。
     */
    public static boolean isCompatible(String version) {
        String value = StringUtils.trimToNull(version);
        if (value == null) {
            return true;
        }
        int dot = value.indexOf('.');
        String major = dot < 0 ? value : value.substring(0, dot);
        try {
            return Integer.parseInt(major) == MAJOR;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
