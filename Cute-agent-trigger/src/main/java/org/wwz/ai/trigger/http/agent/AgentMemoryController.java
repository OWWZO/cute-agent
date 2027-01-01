package org.wwz.ai.trigger.http.agent;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.types.enums.ResponseCode;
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


    /** 统一响应包装：前端 request 拦截器只认 {code:"0000", info, data}。 */
    private Response<Map<String, Object>> ok(Map<String, Object> data) {
        return Response.<Map<String, Object>>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }

    private ResponseEntity<Response<Map<String, Object>>> unavailable() {
        return ResponseEntity.status(503).body(Response.<Map<String, Object>>builder()
                .code(ResponseCode.UN_ERROR.getCode()).info("memory unavailable")
                .data(Map.of("ok", false, "error", "memory unavailable")).build());
    }

    @GetMapping("/files")
    public ResponseEntity<Response<Map<String, Object>>> files() {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        return ResponseEntity.ok(ok(port.listFiles(UserRequestContext.requireUserId())));
    }

    @GetMapping("/file")
    public ResponseEntity<Response<Map<String, Object>>> file(
            @RequestParam("path") String path,
            @RequestParam(value = "from", required = false) Integer from,
            @RequestParam(value = "lines", required = false) Integer lines) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        // 编辑面不传 lines 时全量返回，杜绝默认 200 行截断后保存丢尾；
        // 显式传 lines 才按行段读（与 Agent 工具面语义一致）。
        if (lines == null) {
            return ResponseEntity.ok(ok(port.getFull(UserRequestContext.requireUserId(), path)));
        }
        return ResponseEntity.ok(ok(port.get(UserRequestContext.requireUserId(), path,
                from == null ? 1 : from, lines)));
    }

    @PostMapping("/file")
    public ResponseEntity<Response<Map<String, Object>>> writeFile(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        Object path = body == null ? null : body.get("path");
        Object content = body == null ? null : body.get("content");
        return ResponseEntity.ok(ok(port.writeFile(UserRequestContext.requireUserId(),
                path == null ? null : String.valueOf(path),
                content == null ? "" : String.valueOf(content))));
    }

    @PostMapping("/search")
    public ResponseEntity<Response<Map<String, Object>>> search(@RequestBody Map<String, Object> body) {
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
        return ResponseEntity.ok(ok(port.search(UserRequestContext.requireUserId(),
                queries, maxResults, minScore)));
    }

    @GetMapping("/explain")
    public ResponseEntity<Response<Map<String, Object>>> explain(@RequestParam("target") String target) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        return ResponseEntity.ok(ok(port.explain(UserRequestContext.requireUserId(), target)));
    }

    @PostMapping("/forget/plan")
    public ResponseEntity<Response<Map<String, Object>>> forgetPlan(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        Object query = body == null ? null : body.get("query");
        return ResponseEntity.ok(ok(port.forgetPlan(UserRequestContext.requireUserId(),
                query == null ? null : String.valueOf(query))));
    }

    @PostMapping("/forget/confirm")
    public ResponseEntity<Response<Map<String, Object>>> forgetConfirm(@RequestBody Map<String, Object> body) {
        MemoryIndexPort port = port();
        if (port == null) {
            return unavailable();
        }
        Object planId = body == null ? null : body.get("plan_id");
        if (planId == null && body != null) {
            planId = body.get("planId");
        }
        return ResponseEntity.ok(ok(port.forgetConfirm(UserRequestContext.requireUserId(),
                planId == null ? null : String.valueOf(planId))));
    }
}
