package org.wwz.ai.domain.agent.runtime.events;

import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.apache.commons.lang3.StringUtils;

/**
 * 统一事件信封：内部回调与外部 WebHook 都先归一成该结构，再进入收件内核。
 */
@Value
@Builder
public class InboundEvent {

    public static final String SOURCE_SHELL = "shell";
    public static final String SOURCE_GITHUB = "github";
    public static final String SOURCE_GENERIC = "generic";

    public static final String TYPE_SHELL_COMPLETED = "shell.completed";

    public static final String TRUST_INTERNAL = "INTERNAL";
    public static final String TRUST_UNTRUSTED_EXTERNAL = "UNTRUSTED_EXTERNAL";

    public static final String DELIVERY_WAKE_NOW = "WAKE_NOW";
    public static final String DELIVERY_INBOX_ONLY = "INBOX_ONLY";
    public static final String DELIVERY_BATCH = "BATCH";

    String eventId;
    String idempotencyKey;
    String source;
    String type;
    long occurredAtMs;
    String subjectSessionId;
    String subjectRequestId;
    String subjectTaskId;
    String summary;
    String payloadJson;
    String trustLevel;
    String deliveryMode;

    public static InboundEvent fromJson(JSONObject json) {
        if (json == null) {
            return null;
        }
        JSONObject subject = json.getJSONObject("subject");
        JSONObject payload = json.getJSONObject("payload");
        return InboundEvent.builder()
                .eventId(StringUtils.trimToNull(json.getString("eventId")))
                .idempotencyKey(StringUtils.trimToNull(json.getString("idempotencyKey")))
                .source(StringUtils.trimToNull(json.getString("source")))
                .type(StringUtils.trimToNull(json.getString("type")))
                .occurredAtMs(json.getLongValue("occurredAt"))
                .subjectSessionId(subject == null ? null : StringUtils.trimToNull(subject.getString("sessionId")))
                .subjectRequestId(subject == null ? null : StringUtils.trimToNull(subject.getString("requestId")))
                .subjectTaskId(subject == null ? null : StringUtils.trimToNull(subject.getString("taskId")))
                .summary(json.getString("summary"))
                .payloadJson(payload == null ? "{}" : payload.toJSONString())
                .trustLevel(StringUtils.trimToNull(json.getString("trustLevel")))
                .deliveryMode(StringUtils.trimToNull(json.getString("deliveryMode")))
                .build();
    }
}
