package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.admin.HotspotGroupingCorrectionService;

import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin", "/api/feed/admin"})
public class HotspotAdminGroupingController {

    private final HotspotGroupingCorrectionService service;

    public HotspotAdminGroupingController(HotspotGroupingCorrectionService service) {
        this.service = service;
    }

    @PostMapping("/content/{id}/grouping/detach")
    public ResponseEntity<Response<Map<String, Object>>> detach(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.detach(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/content/{id}/grouping/move")
    public ResponseEntity<Response<Map<String, Object>>> move(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.move(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/content/{id}/grouping/regroup")
    public ResponseEntity<Response<Map<String, Object>>> regroup(
            @PathVariable String id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.regroup(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/stories/{storyId}/merge")
    public ResponseEntity<Response<Map<String, Object>>> merge(
            @PathVariable long storyId, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.merge(storyId, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/stories/{storyId}/digest/rewrite")
    public ResponseEntity<Response<Map<String, Object>>> rewriteDigest(
            @PathVariable long storyId, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.rewriteDigest(storyId, body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }
}
