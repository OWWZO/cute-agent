package org.wwz.ai.trigger.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 事件网关配置：内部 ingest 与外部 WebHook 各自使用独立共享密钥。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "cute.events")
public class EventGatewayProperties {

    /** Python -> Java 内部事件回调共享密钥。 */
    private String internalSecret = "";

    /** GitHub WebHook 密钥（X-Hub-Signature-256）。 */
    private String githubSecret = "";

    /** 通用 HMAC WebHook 密钥。 */
    private String genericSecret = "";

    /** 允许的时间窗（秒），超出窗口的请求视为重放。 */
    private int timestampWindowSeconds = 300;
}
