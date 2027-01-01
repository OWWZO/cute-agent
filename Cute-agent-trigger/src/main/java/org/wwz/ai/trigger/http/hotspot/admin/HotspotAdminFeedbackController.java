package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.admin.HotspotAdminFeedbackService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;

import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin/feedback", "/api/feed/admin/feedback"})
public class HotspotAdminFeedbackController {

    private final HotspotAdminFeedbackService service;

    public HotspotAdminFeedbackController(HotspotAdminFeedbackService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<Response<Map<String, Object>>> list(@RequestParam Map<String, String> query) {
        return HotspotAdminSupport.ok(service.list(query));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<Response<HotspotAdminRepository.FeedbackRow>> patch(
            @PathVariable long id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.patch(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/{id}/ban-email")
    public ResponseEntity<Response<Map<String, Object>>> banEmail(
            @PathVariable long id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.banEmail(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/bans")
    public ResponseEntity<Response<Map<String, Object>>> createBan(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.createBan(body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @DeleteMapping("/bans/{sourceHash}")
    public ResponseEntity<Response<Map<String, Object>>> deleteBan(
            @PathVariable String sourceHash, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.deleteBan(sourceHash,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @GetMapping("/{id}/screenshot")
    public ResponseEntity<byte[]> screenshot(@PathVariable long id) {
        HotspotAdminFeedbackService.Screenshot screenshot = service.screenshot(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(screenshot.contentType()))
                .body(screenshot.bytes());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Response<Map<String, Object>>> delete(
            @PathVariable long id, @RequestBody Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.delete(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }
}
