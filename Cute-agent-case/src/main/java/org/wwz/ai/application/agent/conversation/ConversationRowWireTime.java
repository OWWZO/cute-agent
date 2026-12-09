package org.wwz.ai.application.agent.conversation;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 会话行的时间线 wire 时间统一转换。
 *
 * <p>账本里的 {@code LocalDateTime} 由服务器本地时钟写入，MySQL 连接也按本地时区
 * 读取；轮次头、正文行、工具行必须用同一时区转成 ISO instant。否则同一轮里
 * 两种转换会相差一个时区偏移，前端按时间跨度算“已工作 X”就会出现凭空多出
 * 8 小时。</p>
 */
final class ConversationRowWireTime {

    private ConversationRowWireTime() {
    }

    static String iso(LocalDateTime time) {
        return time == null
                ? null
                : time.atZone(ZoneId.systemDefault()).toInstant().toString();
    }
}
