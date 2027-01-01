package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.admin.HotspotAdminContentService;

import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin/content", "/api/feed/admin/content"})
public class HotspotAdminContentController {

    private final HotspotAdminContentService service;

    public HotspotAdminContentController(HotspotAdminContentService service) {
        this.service = service;
    }

    @GetMapping("/search")
    public ResponseEntity<Response<Map<String, Object>>> search(@RequestParam Map<String, String> query) {
        return HotspotAdminSupport.ok(service.search(query));
    }

    @GetMapping("/{id}/chain")
    public ResponseEntity<Response<Map<String, Object>>> chain(@PathVariable String id) {
        return HotspotAdminSupport.ok(service.chain(id));
    }

    @PostMapping("/{id}/override")
    public ResponseEntity<Response<Map<String, Object>>> override(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.override(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/{id}/visibility")
    public ResponseEntity<Response<Map<String, Object>>> visibility(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.visibility(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/{id}/seo")
    public ResponseEntity<Response<Map<String, Object>>> seo(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.seo(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/{id}/rerun")
    public ResponseEntity<Response<Map<String, Object>>> rerun(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.rerun(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }
}
