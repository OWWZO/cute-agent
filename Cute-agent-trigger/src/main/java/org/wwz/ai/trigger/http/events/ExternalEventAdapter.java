package org.wwz.ai.trigger.http.events;

import org.wwz.ai.domain.agent.runtime.events.InboundEvent;

/**
 * 外部来源适配器：负责验签、字段白名单提取与统一信封翻译，不直接写 Inbox。
 */
public interface ExternalEventAdapter {

    /** 对应 /external/webhooks/{source} 的 source 段。 */
    String source();

    InboundEvent adapt(WebhookRequest request);
}
