package org.wwz.ai.trigger.http.agent;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.agent.favicon.FaviconApplicationService;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconResource;

import java.time.Duration;
import java.util.Optional;

/**
 * 搜索结果站点图标代理：前端 &lt;img&gt; 无法携带 Authorization，因此该端点匿名可读；
 * 只接受域名参数，实际出站抓取经 OutboundUrlGuard 钉住公网 IP。
 */
@RestController
@RequestMapping("/api/agent/favicon")
public class AgentFaviconController {

    private final FaviconApplicationService faviconApplicationService;

    public AgentFaviconController(FaviconApplicationService faviconApplicationService) {
        this.faviconApplicationService = faviconApplicationService;
    }

    @GetMapping
    public ResponseEntity<byte[]> favicon(@RequestParam("domain") String domain) {
        Optional<FaviconResource> resource = faviconApplicationService.resolve(domain);
        if (resource.isEmpty()) {
            return ResponseEntity.notFound()
                    .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)))
                    .build();
        }
        FaviconResource favicon = resource.get();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(favicon.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
                .body(favicon.bytes());
    }
}
