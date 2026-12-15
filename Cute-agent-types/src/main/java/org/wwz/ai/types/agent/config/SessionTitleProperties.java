package org.wwz.ai.types.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 会话标题自动命名配置（{@code autobots.agent.session-title.*}）。
 * <p>生成只发生在会话首轮；关闭开关不会影响已有标题与手动重命名。</p>
 */
@Data
@ConfigurationProperties(prefix = "autobots.agent.session-title")
public class SessionTitleProperties {

    /** 总开关；生产首轮灰度可先设为 false。 */
    private boolean enabled = true;

    /** 专用标题模型引用；空表示跟随会话模型。 */
    private String model = "";

    /** 单次生成的硬超时（毫秒）。 */
    private long timeoutMs = 60_000L;

    /** 首轮输入少于该字符数时保留 first_input，不调用模型。 */
    private int minInputChars = 8;

    /** 标题最大字符数。 */
    private int maxTitleChars = 40;

    /** 送入模型的用户输入最大字符数。 */
    private int maxInputChars = 1_200;
}
