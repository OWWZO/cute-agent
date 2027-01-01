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
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/v1/items/1")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/site/home")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/feed.xml")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/mcp")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/ingest/items")));
        Assert.assertTrue(filter.shouldNotFilter(request("/api/feed/img-proxy")));
    }

    @Test
    public void hotspotAdminPathsRequireAuthenticationAndAdminRole() {
        Assert.assertFalse(filter.shouldNotFilter(request("/api/feed/admin")));
        Assert.assertFalse(filter.shouldNotFilter(request("/api/feed/admin/sources")));
        Assert.assertFalse(filter.shouldNotFilter(request("/api/feed/admin/runs")));
    }

    private static MockHttpServletRequest request(String path) {
        return new MockHttpServletRequest("GET", path);
    }
}
