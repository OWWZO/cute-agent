package org.wwz.ai.trigger.http.admin;

import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.application.catalog.mcp.McpPromptApplicationService;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCompletionResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRuntimeStatus;

import java.util.List;
import java.util.Map;

/**
 * MCP Prompt/Completion 与运行时状态管理接口。
 */
@RestController
@RequestMapping("/api/v1/admin/mcp")
@CrossOrigin(origins = "*", allowedHeaders = "*", methods = {
        RequestMethod.GET, RequestMethod.POST, RequestMethod.OPTIONS
})
public class McpPromptAdminController {

    private final McpPromptApplicationService applicationService;

    public McpPromptAdminController(McpPromptApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    @GetMapping("/{mcpId}/prompts")
    public Response<List<McpPromptInfo>> listPrompts(@PathVariable("mcpId") String mcpId) {
        return response(applicationService.listPrompts(mcpId));
    }

    @PostMapping("/{mcpId}/prompts/get")
    public Response<McpPromptResult> getPrompt(@PathVariable("mcpId") String mcpId,
                                               @RequestBody Map<String, Object> request) {
        String name = request == null ? null : String.valueOf(request.get("name"));
        Object rawArguments = request == null ? null : request.get("arguments");
        @SuppressWarnings("unchecked")
        Map<String, Object> arguments = rawArguments instanceof Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
        return response(applicationService.getPrompt(mcpId, name, arguments));
    }

    @PostMapping("/{mcpId}/completions")
    public Response<McpCompletionResult> complete(@PathVariable("mcpId") String mcpId,
                                                  @RequestBody Map<String, Object> request) {
        return response(applicationService.complete(
                mcpId,
                request == null ? null : String.valueOf(request.get("promptName")),
                request == null ? null : String.valueOf(request.get("argumentName")),
                request == null ? null : String.valueOf(request.get("value"))));
    }

    @GetMapping("/{mcpId}/runtime-status")
    public Response<McpRuntimeStatus> runtimeStatus(@PathVariable("mcpId") String mcpId) {
        return response(applicationService.runtimeStatus(mcpId));
    }

    private static <T> Response<T> response(ApplicationResult<T> result) {
        return Response.<T>builder()
                .code(result.code())
                .info(result.info())
                .data(result.data())
                .build();
    }
}
