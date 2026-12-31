package org.wwz.ai.domain.agent.runtime.tool.common.canvas;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.CanvasPublishToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRefMapper;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发布当前会话工作区中已经存在的 HTML 文件。
 * <p>
 * 文件由 workspace_write/edit 写入、登记并建立 artifact；本工具只生成稳定的
 * preview/download URL，并按需通知前端打开预览，避免再次上传或登记同一文件。
 * </p>
 */
@Slf4j
public class CanvasPublishTool implements BaseTool {

    private static final String HTML_MODE = "html";

    @Override
    public String getName() {
        return CanvasToolNames.CANVAS_PUBLISH;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.WORKSPACE, false, false, false);
    }

    @Override
    public String getDescription() {
        // 不要把模型指向任何具体工具名：canvas 组与界面通道（openui）各自独立装配，
        // 写死 emit_ui_tree 之类会在对应能力未装配时变成幻觉调用。
        return "Publish an existing HTML file from the active workspace into the preview panel. "
                + "Use ONLY when the user explicitly wants a standalone HTML page / webpage / printable report, "
                + "or page-scale layout that cannot live inside the conversation. "
                + "Charts / KPI / dashboards / multi-card UI belong to the in-conversation interface channel "
                + "(or a chart/document generator when a static export is required), not to this tool. "
                + "First write the page with workspace_write, then pass its html_path. "
                + "html_path is required; this tool does not accept inline HTML or upload/register files.";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> title = new HashMap<>();
        title.put("type", "string");
        title.put("description", "Canvas title shown to the user.");

        Map<String, Object> htmlPath = new HashMap<>();
        htmlPath.put("type", "string");
        htmlPath.put("description", "Required path to an existing HTML file under the active workspace.");

        Map<String, Object> openInPanel = new HashMap<>();
        openInPanel.put("type", "boolean");
        openInPanel.put("description", "Whether to notify the UI to open the preview panel. Default true.");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("title", title);
        properties.put("html_path", htmlPath);
        properties.put("open_in_panel", openInPanel);

        Map<String, Object> parameters = new HashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("html_path"));
        parameters.put("additionalProperties", false);
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        String title = "Canvas";
        try {
            Map<String, Object> params = input instanceof Map<?, ?> map
                    ? castMap(map)
                    : Map.of();
            title = StringUtils.defaultIfBlank(stringVal(params.get("title")), "Canvas");
            String htmlPath = stringVal(params.get("html_path"));
            boolean salvaged = Boolean.TRUE.equals(params.get("__salvaged"));
            boolean openInPanel = params.get("open_in_panel") == null
                    || Boolean.TRUE.equals(params.get("open_in_panel"))
                    || "true".equalsIgnoreCase(String.valueOf(params.get("open_in_panel")));

            if (StringUtils.isBlank(htmlPath)) {
                return failure(title, "html_path is required; write the file with workspace_write first");
            }
            if (context == null || context.getRuntimeDependencies() == null) {
                return failure(title, "canvas_publish requires an active agent context");
            }

            // 校验走 Home API stat（size/是否文件），路径守卫以 Home
            // 为界在 Python 侧；Java 不再本地 toRealPath 直读 Home
            // （Java 直读 Home 迁移第一批）。
            var homeFileClient = context.getRuntimeDependencies()
                    .getOptionalHomeFileClient();
            if (homeFileClient == null || !homeFileClient.isAvailable()
                    || StringUtils.isBlank(context.getUserId())) {
                return failure(title, "canvas_publish home file service unavailable");
            }
            String relativePath = normalizeHomeRelativePath(htmlPath);
            if (relativePath == null) {
                return failure(title, "html_path not found or outside the active workspace: " + htmlPath);
            }
            var stat = homeFileClient.stat(context.getUserId(), relativePath, "");
            if (!stat.exists() || stat.isDir()) {
                return failure(title, "html_path not found or outside the active workspace: " + htmlPath);
            }
            relativePath = stat.path();
            int fileSize = (int) Math.min(
                    stat.size() == null ? 0L : stat.size(), Integer.MAX_VALUE);
            String fileName = relativePath.substring(
                    relativePath.lastIndexOf('/') + 1);

            CuteConfig cuteConfig = context.getRuntimeDependencies().requireCuteConfig();
            if (cuteConfig == null || StringUtils.isBlank(cuteConfig.getCodeInterpreterUrl())) {
                return failure(title, "canvas_publish file service URL is not configured");
            }
            // 旧 /v1/file_tool/{preview,download}/{sessionId}/... 公开 URL
            // 已下线：改签名预览形式，票据绑定 owner+homePath。
            String previewUrl = buildSignedPreviewUrl(cuteConfig, relativePath, context);
            String downloadUrl = previewUrl;
            FileArtifactPort fileArtifactPort = context.getRuntimeDependencies().getFileArtifactPort();
            if (fileArtifactPort == null) {
                return failure(title, "canvas_publish URL verification is unavailable");
            }
            // 发布链接必须现场读回一次，避免"生成了链接但 404"被当成成功。
            fileArtifactPort.readBytes(previewUrl, 10L);
            fileArtifactPort.readBytes(downloadUrl, 10L);

            List<CodeInterpreterResponse.FileInfo> fileInfo = new ArrayList<>();
            fileInfo.add(CodeInterpreterResponse.FileInfo.builder()
                    .fileName(fileName)
                    .relativePath(relativePath)
                    .ossUrl(downloadUrl)
                    .domainUrl(previewUrl)
                    .fileSize(fileSize)
                    .build());

            ToolArtifactSource artifactSource = context.getCurrentToolArtifactSource();
            if (openInPanel && context.getPrinter() != null) {
                String toolCallId = artifactSource == null ? null : artifactSource.getToolCallId();
                CodeInterpreterResponse htmlResponse = CodeInterpreterResponse.builder()
                        .isFinal(true)
                        .toolCallId(toolCallId)
                        .fileInfo(fileInfo)
                        .data(title)
                        .codeOutput(title)
                        .build();
                String digitalEmployee = context.getToolCollection() == null
                        ? null
                        : context.getToolCollection().getDigitalEmployee(getName());
                context.getPrinter().send(toolCallId, "html", htmlResponse, digitalEmployee, true);
            }

            CanvasPublishToolOutput structuredOutput = CanvasPublishToolOutput.builder()
                    .title(title)
                    .mode(HTML_MODE)
                    .primaryFileName(fileName)
                    .previewUrl(previewUrl)
                    .downloadUrl(downloadUrl)
                    .openInPanel(openInPanel)
                    .salvaged(salvaged)
                    .fileRefs(ToolFileRefMapper.fromCodeInterpreterFileInfo(fileInfo))
                    .build();
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("message", "Canvas published.");
            fields.put("title", title);
            fields.put("mode", HTML_MODE);
            fields.put("fileName", fileName);
            fields.put("relativePath", relativePath);
            fields.put("openInPanel", openInPanel);
            fields.put("salvaged", salvaged);
            return ToolResultPayload.okData(getName(), fields, structuredOutput);
        } catch (Exception e) {
            log.error("{} canvas_publish error", context == null ? "-" : context.getRequestId(), e);
            return failure(title, "canvas_publish failed: " + e.getMessage());
        }
    }

    /**
     * html_path 归一为 Home 相对逻辑路径：相对路径按 Home 根解释
     * （与旧本地 sessionRoot.resolve 同口径，cwd 不参与）；绝对
     * 路径/盘符/逃逸 Home 的 {@code ..} 一律拒绝，真实存在性与
     * symlink 守卫由 Python Home API stat 判定。
     */
    private String normalizeHomeRelativePath(String htmlPath) {
        String normalized = htmlPath.trim().replace('\\', '/');
        if (StringUtils.isBlank(normalized) || normalized.startsWith("/")
                || normalized.startsWith("~")
                || normalized.matches("^[A-Za-z]:.*")
                || normalized.indexOf('\0') >= 0) {
            return null;
        }
        java.util.Deque<String> stack = new java.util.ArrayDeque<>();
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (stack.isEmpty()) {
                    return null;
                }
                stack.removeLast();
            } else {
                stack.addLast(segment);
            }
        }
        return stack.isEmpty() ? null : String.join("/", stack);
    }

    private String buildSignedPreviewUrl(CuteConfig cuteConfig, String relativePath,
                                         AgentContext context) {
        var homeFileClient = context.getRuntimeDependencies().getOptionalHomeFileClient();
        if (homeFileClient == null || !homeFileClient.isAvailable()
                || StringUtils.isBlank(context.getUserId())) {
            throw new IllegalStateException("canvas_publish home file service unavailable");
        }
        String ticket = context.getRuntimeDependencies()
                .previewTicket(context.getUserId(), relativePath);
        String baseUrl = StringUtils.removeEnd(cuteConfig.getCodeInterpreterUrl(), "/");
        return baseUrl + "/v1/home/transfer/preview?ticket="
                + URLEncoder.encode(ticket, StandardCharsets.UTF_8);
    }

    private ToolResultPayload failure(String title, String message) {
        return ToolResultPayload.failure(
                message,
                message,
                CanvasPublishToolOutput.builder()
                        .title(title)
                        .mode(HTML_MODE)
                        .build(),
                message
        );
    }

    private Map<String, Object> castMap(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (e.getKey() != null) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        return out;
    }

    private String stringVal(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }
}
