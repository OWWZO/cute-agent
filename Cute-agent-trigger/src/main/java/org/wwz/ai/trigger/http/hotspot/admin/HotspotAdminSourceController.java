package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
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
import org.wwz.ai.application.hotspot.admin.HotspotAdminSourceService;

import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin/sources", "/api/feed/admin/sources"})
public class HotspotAdminSourceController {

    private final HotspotAdminSourceService service;

    public HotspotAdminSourceController(HotspotAdminSourceService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<Response<Map<String, Object>>> list(@RequestParam Map<String, String> query) {
        return HotspotAdminSupport.ok(service.list(query));
    }

    @PostMapping("/preview")
    public ResponseEntity<Response<Map<String, Object>>> previewDraft(
            @RequestBody Map<String, Object> body) {
        return HotspotAdminSupport.ok(service.previewDraft(body));
    }

    @PostMapping
    public ResponseEntity<Response<Object>> create(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.create(body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Response<Map<String, Object>>> detail(@PathVariable String id) {
        return HotspotAdminSupport.ok(service.detail(id));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<Response<Object>> patch(@PathVariable String id,
                                                  @RequestBody Map<String, Object> body,
                                                  HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.patch(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/{id}/preview")
    public ResponseEntity<Response<Map<String, Object>>> previewSaved(@PathVariable String id) {
        return HotspotAdminSupport.ok(service.previewSaved(id));
    }

    @PostMapping("/{id}/fetch")
    public ResponseEntity<Response<Map<String, Object>>> fetch(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.fetchNow(id, body == null ? Map.of() : body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Response<Map<String, Object>>> delete(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.delete(id, body == null ? Map.of() : body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }
}
