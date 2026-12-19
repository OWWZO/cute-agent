package org.wwz.ai.infrastructure.dao.cute.po;

import lombok.Data;

@Data
public class EventSubscriptionPO {
    private Long id;
    private String source;
    private String filterJson;
    private String targetSessionId;
    private String deliveryMode;
    private Integer enabled;
    private Integer deleted;
}
