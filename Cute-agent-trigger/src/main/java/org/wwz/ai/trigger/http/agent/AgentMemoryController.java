package org.wwz.ai.trigger.http.agent;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.List;
import java.util.Map;

/**
 * 记忆 HTTP 接口（spec 034 第 4 批 T048）：记忆目录浏览/编辑、搜索溯源、
 * 遗忘两步。owner 只从登录上下文取，请求体不得自报 owner。
 */
@RestController
@RequestMapping("/api/agent/memory")
public class AgentMemoryController {

    private final ObjectProvider<MemoryIndexPort> memoryProvider;

    public AgentMemoryController(ObjectProvider<MemoryIndexPort> memoryProvider) {
        this.memoryProvider = memoryProvider;
    }

    private MemoryIndexPort port() {
        return memoryProvider.getIfAvailable();
    }

    private ResponseEntity<Map<String, Object>> unavailable() {
        return ResponseEntity.status(503).body(Map.of("ok", false, "error", "memory unavailable"));
    }

    @GetMapping("/files")
    public ResponseEntity<Map<String, Object>> files() {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        return ResponseEntity.ok(port.listFiles(UserRequestContext.requireUserId()));
    }

    @GetMapping("/file")
    public ResponseEntity<Map<String, Object>> file(
            @RequestParam("path") String path,
            @RequestParam(value = "from", required = false) Integer from,
            @RequestParam(value = "lines", required = false) Integer lines) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        return ResponseEntity.ok(port.get(UserRequestContext.requireUserId(), path,
                from == null ? 1 : from, lines == null ? 0 : lines));
    }

    @PostMapping("/file")
    public ResponseEntity<Map<String, Object>> writeFile(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        Object path = body == null ? null : body.get("path");
        Object content = body == null ? null : body.get("content");
        return ResponseEntity.ok(port.writeFile(UserRequestContext.requireUserId(),
                path == null ? null : String.valueOf(path),
                content == null ? "" : String.valueOf(content)));
    }

    @PostMapping("/search")
    public ResponseEntity<Map<String, Object>> search(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        List<String> queries = List.of();
        int maxResults = 8;
        double minScore = 0;
        if (body != null) {
            Object q = body.get("queries");
            if (q instanceof List<?> list) {
                queries = list.stream().map(String::valueOf).limit(3).toList();
            } else if (body.get("query") != null) {
                queries = List.of(String.valueOf(body.get("query")));
            }
            if (body.get("maxResults") instanceof Number n) {
                maxResults = n.intValue();
            }
            if (body.get("minScore") instanceof Number n) {
                minScore = n.doubleValue();
            }
        }
        return ResponseEntity.ok(port.search(UserRequestContext.requireUserId(),
                queries, maxResults, minScore));
    }

    @GetMapping("/explain")
    public ResponseEntity<Map<String, Object>> explain(@RequestParam("target") String target) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        return ResponseEntity.ok(port.explain(UserRequestContext.requireUserId(), target));
    }

    @PostMapping("/forget/plan")
    public ResponseEntity<Map<String, Object>> forgetPlan(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        Object query = body == null ? null : body.get("query");
        return ResponseEntity.ok(port.forgetPlan(UserRequestContext.requireUserId(),
                query == null ? null : String.valueOf(query)));
    }

    @PostMapping("/forget/confirm")
    public ResponseEntity<Map<String, Object>> forgetConfirm(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        Object planId = body == null ? null : body.get("plan_id");
        if (planId == null && body != null) {
            planId = body.get("planId");
        }
        return ResponseEntity.ok(port.forgetConfirm(UserRequestContext.requireUserId(),
                planId == null ? null : String.valueOf(planId)));
    }
}
