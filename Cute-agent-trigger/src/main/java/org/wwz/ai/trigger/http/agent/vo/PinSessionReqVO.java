package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 置顶/取消置顶会话请求。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PinSessionReqVO {

    private Boolean pinned;
}
