package org.wwz.ai.trigger.http.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.wwz.ai.application.auth.IAuthApplicationService;

public class HotspotAuthBoundaryTest {

    private final AuthenticationFilter filter = new AuthenticationFilter(
            Mockito.mock(IAuthApplicationService.class), new ObjectMapper());

    @Test
    public void publicHotspotPathsAreAnonymous() {
        Assert.assertTrue(filter.shouldNotFilter(request("/api/hotspot/v1/items/1")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/hotspot/site/home")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/hotspot/feed.xml")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/hotspot/mcp")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/hotspot/ingest/items")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/hotspot/img-proxy")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/v1/items/1")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/site/home")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/feed.xml")));
    }

    @Test
    public void hotspotAdminPathsRequireAuthenticationAndAdminRole() {
        Assert.assertFalse(filter.shouldNotFilter(request("/api/hotspot/admin")));
        Assert.assertFalse(filter.shouldNotFilter(request("/api/hotspot/admin/sources")));
        Assert.assertFalse(filter.shouldNotFilter(request("/api/hotspot/admin/runs")));
        Assert.assertFalse(filter.shouldNotFilter(request("/api/feed/admin")));
        Assert.assertFalse(filter.shouldNotFilter(request("/api/feed/admin/sources")));
    }

    private static MockHttpServletRequest request(String path) {
        return new MockHttpServletRequest("GET", path);
    }
}
