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

    /**
     * 单个 WebHook / 内部事件请求体的最大字节数。
     *
     * <p>验签需要原始 body，所以必须在进入 Controller 之前就按 Content-Length
     * 拒绝超大请求，否则未授权的大 body 会先占满内存。</p>
     */
    private int maxBodyBytes = 256 * 1024;
}
