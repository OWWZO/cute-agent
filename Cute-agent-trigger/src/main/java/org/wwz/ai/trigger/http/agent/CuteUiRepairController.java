package org.wwz.ai.trigger.http.agent;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.domain.agent.adapter.repository.ICuteUiRepairIntentRepository;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiAutofixService;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiDiagnostic;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairBlock;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JS 界面修复入口；与旧 OpenUI DSL 修复接口隔离。
 */
@RestController
@RequestMapping("/api/agent/cuteui")
public class CuteUiRepairController {

    private final CuteUiAutofixService autofixService;
    private final ICuteUiRepairIntentRepository repairIntentRepository;

    public CuteUiRepairController(CuteUiAutofixService autofixService,
                                  ICuteUiRepairIntentRepository repairIntentRepository) {
        this.autofixService = autofixService;
        this.repairIntentRepository = repairIntentRepository;
    }

    @PostMapping("/repair")
    public ResponseEntity<?> repair(@RequestBody(required = false) Map<String, Object> body) {
        String source = body == null ? null : asString(body.get("source"));
        List<CuteUiDiagnostic> diagnostics = parseDiagnostics(body == null ? null : body.get("diagnostics"));
        String feedback = body == null ? null : asString(body.get("feedback"));
        CuteUiRepairResult result = autofixService.fixWithIntent(source, diagnostics, feedback);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.status());
        payload.put("blocks", result.blocks().stream()
                .map(CuteUiRepairController::blockMap)
                .toList());
        if (result.model() != null) {
            payload.put("model", result.model());
        }
        if (result.message() != null) {
            payload.put("message", result.message());
        }
        return ResponseEntity.ok(payload);
    }

    /** 意图落库（覆盖式）；只保存前端验收通过的内容。 */
    @PostMapping("/repair/intents")
    public ResponseEntity<?> saveIntents(@RequestBody(required = false) Map<String, Object> body) {
        String sessionId = body == null ? null : asString(body.get("sessionId"));
        String messageId = body == null ? null : asString(body.get("messageId"));
        String programHash = body == null ? null : asString(body.get("programHash"));
        String model = body == null ? null : asString(body.get("model"));
        if (isBlank(sessionId) || isBlank(messageId) || !isSha256(programHash)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "sessionId/messageId 必填，programHash 须为 SHA-256"));
        }
        List<CuteUiRepairBlock> blocks = parseBlocks(body == null ? null : body.get("blocks"));
        if (blocks.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "blocks 为空，不落库"));
        }
        try {
            repairIntentRepository.saveAll(sessionId, messageId, programHash, blocks, model);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("message", "落库失败"));
        }
        return ResponseEntity.ok(Map.of("saved", true, "count", blocks.size()));
    }

    /** 按 session/message/原始源码 hash 重放修复意图。 */
    @GetMapping("/repair/intents")
    public ResponseEntity<?> listIntents(@RequestParam("sessionId") String sessionId,
                                         @RequestParam("messageId") String messageId,
                                         @RequestParam("programHash") String programHash) {
        if (isBlank(sessionId) || isBlank(messageId) || !isSha256(programHash)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "sessionId/messageId 必填，programHash 须为 SHA-256"));
        }
        try {
            List<CuteUiRepairBlock> intents =
                    repairIntentRepository.listByProgram(sessionId, messageId, programHash);
            List<Map<String, Object>> blocks = new ArrayList<>(intents.size());
            for (int i = 0; i < intents.size(); i++) {
                CuteUiRepairBlock intent = intents.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("intentIndex", i);
                item.put("searchText", intent.searchText());
                item.put("replaceText", intent.replaceText());
                blocks.add(item);
            }
            return ResponseEntity.ok(Map.of("blocks", blocks));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("message", "查询失败"));
        }
    }

    private static Map<String, Object> blockMap(CuteUiRepairBlock block) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("searchText", block.searchText());
        out.put("replaceText", block.replaceText());
        return out;
    }

    private static List<CuteUiRepairBlock> parseBlocks(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<CuteUiRepairBlock> blocks = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            String searchText = asString(map.get("searchText"));
            if (searchText == null || searchText.isBlank()) {
                continue;
            }
            blocks.add(new CuteUiRepairBlock(searchText, asString(map.get("replaceText"))));
        }
        return blocks;
    }

    private static List<CuteUiDiagnostic> parseDiagnostics(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<CuteUiDiagnostic> diagnostics = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            diagnostics.add(new CuteUiDiagnostic(
                    asString(map.get("phase")),
                    asString(map.get("errorType")),
                    asInteger(map.get("line")),
                    asInteger(map.get("column")),
                    asString(map.get("message")),
                    asString(map.get("snippet")),
                    asString(map.get("expected")),
                    asString(map.get("sourceHash"))));
        }
        return diagnostics;
    }

    private static String asString(Object value) {
        return value instanceof String text ? text : null;
    }

    private static Integer asInteger(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isSha256(String value) {
        return value != null && value.matches("[0-9a-fA-F]{64}");
    }
}
