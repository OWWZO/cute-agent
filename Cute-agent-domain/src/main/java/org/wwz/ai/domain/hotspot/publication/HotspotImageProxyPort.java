package org.wwz.ai.domain.hotspot.publication;

import java.time.Instant;

public interface HotspotImageProxyPort {

    ProxyResponse proxy(ProxyRequest request);

    void prepare(String url, String mode, Instant now);

    record ProxyRequest(String url, String mode, String exp, String sig, String range,
                        boolean head, Instant now) {
    }

    record ProxyResponse(int status, String contentType, byte[] body, long contentLength,
                         String etag, String cacheControl, String contentRange,
                         String acceptRanges, String sigHeader, String errorText) {
        public static ProxyResponse error(int status, String sigHeader, String cacheControl,
                                          String errorText) {
            return new ProxyResponse(status, "text/plain; charset=utf-8", null, 0, null,
                    cacheControl, null, null, sigHeader, errorText);
        }
    }
}
