package org.wwz.ai.domain.agent.conversation.favicon;

import java.io.IOException;

/**
 * 站点图标抓取端口：只负责按 URL 取回原始响应，出站安全校验与网络实现放在基础设施层。
 */
public interface FaviconFetchPort {

    Result fetch(String url, int maxRedirects, int maxBytes) throws IOException;

    record Result(int status,
                  String contentType,
                  String finalUrl,
                  byte[] body,
                  boolean truncated) {
        public boolean isOk() {
            return status == 200 && body != null && body.length > 0 && !truncated;
        }
    }
}
