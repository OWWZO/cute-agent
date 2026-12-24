package org.wwz.ai.domain.hotspot.publication;

public interface HotspotOgRendererPort {

    OgImage render(OgRenderRequest request);

    record OgRenderRequest(String cacheKey, int width, int height,
                           String siteName, String title, String subtitle, String summary) {
    }

    record OgImage(byte[] png, String etag) {
    }
}
