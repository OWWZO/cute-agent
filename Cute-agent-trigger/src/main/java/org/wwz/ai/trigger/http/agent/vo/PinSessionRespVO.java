package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 置顶/取消置顶会话返回。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PinSessionRespVO {

    private String sessionId;

    /** 落库后的置顶时间；取消置顶为 null。 */
    private LocalDateTime pinnedAt;
}
