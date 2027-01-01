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
import org.wwz.ai.application.hotspot.admin.HotspotAdminRunsService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin", "/api/feed/admin"})
public class HotspotAdminRunsController {

    private final HotspotAdminRunsService service;

    public HotspotAdminRunsController(HotspotAdminRunsService service) {
        this.service = service;
    }

    @GetMapping("/runs/overview")
    public ResponseEntity<Response<Map<String, Object>>> overview() {
        return HotspotAdminSupport.ok(service.overview());
    }

    @GetMapping("/jobs")
    public ResponseEntity<Response<Map<String, Object>>> jobs(@RequestParam Map<String, String> query) {
        return HotspotAdminSupport.ok(service.listJobs(query));
    }

    @PostMapping("/jobs/{id}/retry")
    public ResponseEntity<Response<Object>> retry(@PathVariable long id,
                                                  @RequestBody Map<String, Object> body,
                                                  HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.retry(id, body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/jobs/requeue-failed")
    public ResponseEntity<Response<Map<String, Object>>> requeueFailed(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.requeueFailed(body, HotspotAdminSupport.actor(request),
                HotspotAdminSupport.requestId(request)));
    }

    @GetMapping("/workers")
    public ResponseEntity<Response<List<Map<String, Object>>>> workers() {
        return HotspotAdminSupport.ok(service.workers());
    }
}
