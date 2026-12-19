package org.wwz.ai.domain.agent.runtime.events;

import lombok.Builder;
import lombok.Value;

/**
 * 外部事件订阅：filterJson 是扁平 JSON 对象，按 key=value 匹配事件信封字段与 payload 字段。
 */
@Value
@Builder
public class ExternalEventSubscription {

    Long id;
    String source;
    String filterJson;
    String targetSessionId;
    String deliveryMode;
    boolean enabled;
}
