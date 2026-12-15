package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 手动重命名会话返回。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RenameSessionRespVO {

    private String sessionId;

    private String title;

    private String titleSource;
}
