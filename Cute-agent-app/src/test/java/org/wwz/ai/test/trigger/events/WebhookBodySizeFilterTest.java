package org.wwz.ai.test.trigger.events;

import jakarta.servlet.FilterChain;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.wwz.ai.trigger.config.EventGatewayProperties;
import org.wwz.ai.trigger.http.events.WebhookBodySizeFilter;

import java.nio.charset.StandardCharsets;

/**
 * 验签之前就要拒绝超大 body：否则未授权请求会先把内存占满。
 */
public class WebhookBodySizeFilterTest {

    @Test
    public void rejectsOversizedWebhookByContentLength() throws Exception {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setMaxBodyBytes(1024);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/external/webhooks/github");
        request.setContent(new byte[2048]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        CountingChain chain = new CountingChain();

        new WebhookBodySizeFilter(properties).doFilter(request, response, chain);

        Assert.assertEquals(413, response.getStatus());
        Assert.assertFalse("超限请求不得进入 Controller", chain.invoked);
    }

    @Test
    public void rejectsOversizedInternalIngest() throws Exception {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setMaxBodyBytes(16);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/events/ingest");
        request.setContent("x".repeat(64).getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        CountingChain chain = new CountingChain();

        new WebhookBodySizeFilter(properties).doFilter(request, response, chain);

        Assert.assertEquals(413, response.getStatus());
        Assert.assertFalse(chain.invoked);
    }

    @Test
    public void passesThroughRequestsUnderTheLimit() throws Exception {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setMaxBodyBytes(1024);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/external/webhooks/generic");
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        CountingChain chain = new CountingChain();

        new WebhookBodySizeFilter(properties).doFilter(request, response, chain);

        Assert.assertTrue(chain.invoked);
        Assert.assertEquals(200, response.getStatus());
    }

    @Test
    public void ignoresUnrelatedPaths() throws Exception {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setMaxBodyBytes(1);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/chat");
        request.setContent(new byte[1024]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        CountingChain chain = new CountingChain();

        new WebhookBodySizeFilter(properties).doFilter(request, response, chain);

        Assert.assertTrue(chain.invoked);
    }

    private static final class CountingChain implements FilterChain {
        private boolean invoked;

        @Override
        public void doFilter(jakarta.servlet.ServletRequest request,
                             jakarta.servlet.ServletResponse response) {
            invoked = true;
        }
    }
}
