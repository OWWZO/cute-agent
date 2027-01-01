package org.wwz.ai.trigger.http.hotspot.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.hotspot.operations.HotspotAdminOperationsService;
import org.wwz.ai.application.hotspot.operations.HotspotDiscoveryPushService;

import java.util.Map;

@RestController
@RequestMapping({"/api/hotspot/admin/operations", "/api/feed/admin/operations"})
public class HotspotAdminOperationsController {

    private final HotspotAdminOperationsService service;

    public HotspotAdminOperationsController(HotspotAdminOperationsService service) {
        this.service = service;
    }

    @GetMapping("/status")
    public ResponseEntity<Response<Map<String, Object>>> status() {
        return HotspotAdminSupport.ok(service.overview());
    }

    @PostMapping("/backup")
    public ResponseEntity<Response<Map<String, Object>>> backup(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.runBackup(body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/cleanup")
    public ResponseEntity<Response<Map<String, Integer>>> cleanup(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.runCleanup(body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @PatchMapping("/push")
    public ResponseEntity<Response<Map<String, Object>>> patchPush(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.patchPush(body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/push/indexnow")
    public ResponseEntity<Response<HotspotDiscoveryPushService.PushResult>> triggerIndexNow(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.triggerIndexNow(body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }

    @PostMapping("/push/baidu")
    public ResponseEntity<Response<HotspotDiscoveryPushService.PushResult>> triggerBaidu(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return HotspotAdminSupport.ok(service.triggerBaidu(body,
                HotspotAdminSupport.actor(request), HotspotAdminSupport.requestId(request)));
    }
}
