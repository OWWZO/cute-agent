package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 核心工具的 {@code outputSchema} 定义。
 *
 * <p>描述工具成功返回的 {@code llmData} 形状；{@code okData} 注入的 {@code tool}/{@code ok}
 * 传输字段允许额外存在。只声明稳定字段，新增可选字段不破坏校验。</p>
 */
public final class ToolOutputSchemas {

    private ToolOutputSchemas() {
    }

    public static Map<String, Object> workspaceRead() {
        Map<String, Object> text = obj(props(
                "type", enumString("text"),
                "filePath", string(),
                "content", string(),
                "numLines", integer(),
                "startLine", integer(),
                "totalLines", integer(),
                "sizeBytes", integer(),
                "bytesRead", integer(),
                "truncated", bool(),
                "truncatedByTokenCap", bool(),
                "partialViewNotice", string(), "homePath", string()
        ), List.of("type", "filePath", "content", "numLines", "startLine", "totalLines"));
        Map<String, Object> dimensions = obj(props(
                "originalWidth", integer(),
                "originalHeight", integer(),
                "displayWidth", integer(),
                "displayHeight", integer()
        ), List.of());
        Map<String, Object> image = obj(props(
                "type", enumString("image"),
                "base64", string(),
                "mimeType", enumString("image/jpeg", "image/png", "image/gif", "image/webp"),
                "originalSize", integer(),
                "transformedSize", integer(),
                "resized", bool(),
                "compressed", bool(),
                "compressionStrategy", string(),
                "dimensions", dimensions
        ), List.of("type", "base64", "mimeType", "originalSize"));
        Map<String, Object> video = obj(props(
                "type", enumString("video"),
                "base64", string(),
                "mimeType", enumString("video/mp4", "video/quicktime", "video/webm",
                        "video/x-matroska", "video/x-m4v", "video/x-msvideo"),
                "originalSize", integer()
        ), List.of("type", "base64", "mimeType", "originalSize"));
        Map<String, Object> pdf = obj(props(
                "type", enumString("pdf"),
                "filePath", string(),
                "base64", string(),
                "originalSize", integer(),
                "pages", string()
        ), List.of("type", "filePath", "base64", "originalSize"));
        Map<String, Object> parts = obj(props(
                "type", enumString("parts"),
                "filePath", string(),
                "numParts", integer(),
                "originalSize", integer(),
                "pages", array(object())
        ), List.of("type", "filePath", "numParts", "originalSize", "pages"));
        Map<String, Object> notebook = obj(props(
                "type", enumString("notebook"),
                "notebookPath", string(),
                "cells", array(object())
        ), List.of("type", "notebookPath", "cells"));
        Map<String, Object> unchanged = obj(props(
                "type", enumString("file_unchanged"),
                "filePath", string(),
                "homePath", string()
        ), List.of("type", "filePath"));
        return anyOf(text, image, video, pdf, parts, notebook, unchanged);
    }

    public static Map<String, Object> workspaceWrite() {
        return obj(props(
                "type", enumString("create", "update"),
                "filePath", string(),
                "content", string(),
                "structuredPatch", array(diffHunk()),
                "originalFile", nullableString(),
                "userModified", bool(), "homePath", string()
        ), List.of("type", "filePath", "content", "structuredPatch", "originalFile"));
    }

    public static Map<String, Object> workspaceEdit() {
        return obj(props(
                "filePath", string(),
                "oldString", string(),
                "newString", string(),
                "originalFile", string(),
                "structuredPatch", array(diffHunk()),
                "userModified", bool(), "homePath", string(),
                "replaceAll", bool(),
                "matchStrategy", string(),
                "matchCandidateCount", integer()
        ), List.of("filePath", "oldString", "newString", "originalFile", "structuredPatch",
                "userModified", "replaceAll"));
    }

    public static Map<String, Object> workspaceList() {
        Map<String, Object> entry = obj(props(
                "type", string(),
                "path", string(),
                "bytes", integer()
        ), List.of("type", "path"));
        return obj(props(
                "path", string(),
                "entries", array(entry),
                "truncated", bool()
        ), List.of("path", "entries"));
    }

    public static Map<String, Object> workspaceCd() {
        return obj(props(
                "cwd", string(),
                "previousCwd", string(),
                "persisted", bool()
        ), List.of("cwd", "previousCwd", "persisted"));
    }

    public static Map<String, Object> workspaceGlob() {
        return obj(props(
                "durationMs", integer(),
                "numFiles", integer(),
                "filenames", array(string()),
                "truncated", bool()
        ), List.of("durationMs", "numFiles", "filenames", "truncated"));
    }

    public static Map<String, Object> workspaceGrep() {
        return obj(props(
                "mode", enumString("content", "files_with_matches", "count"),
                "durationMs", integer(),
                "numFiles", integer(),
                "filenames", array(string()),
                "content", string(),
                "numLines", integer(),
                "numMatches", integer(),
                "truncated", bool(),
                "appliedLimit", integer(),
                "appliedOffset", integer()
        ), List.of("mode", "durationMs", "numFiles", "filenames", "truncated"));
    }

    private static Map<String, Object> diffHunk() {
        return obj(props(
                "oldStart", integer(),
                "oldLines", integer(),
                "newStart", integer(),
                "newLines", integer(),
                "lines", array(string())
        ), List.of("oldStart", "oldLines", "newStart", "newLines", "lines"));
    }

    public static Map<String, Object> bash() {
        Map<String, Object> producedFile = obj(props(
                "file_name", string(),
                "relative_path", string(),
                "file_size", integer()
        ), List.of());
        return obj(props(
                "tool", string(),
                "ok", bool(),
                "exit_code", nullableInteger(),
                "stdout", string(),
                "stderr", string(),
                "truncated", bool(),
                "timed_out", bool(),
                "duration_ms", number(),
                "cwd", string(),
                "workspace_sync", object(),
                "deleted_files", array(string()),
                "produced_files", array(producedFile)
        ), List.of("tool", "ok", "exit_code", "stdout", "stderr", "truncated", "timed_out", "duration_ms", "cwd"));
    }

    public static Map<String, Object> execCommand() {
        return shellSessionSchema();
    }

    public static Map<String, Object> writeStdin() {
        return shellSessionSchema();
    }

    private static Map<String, Object> shellSessionSchema() {
        return obj(props(
                "tool", string(),
                "ok", bool(),
                "status", string(),
                "command_status", string(),
                "session_id", string(),
                "command_id", string(),
                "output", string(),
                "cursor", integer(),
                "exit_code", nullableInteger(),
                "command_exit_code", nullableInteger(),
                "truncated", bool(),
                "timed_out", bool(),
                "backend", string(),
                "pty", bool(),
                "cwd", string(),
                "sync_warning", string()
        ), List.of("tool", "ok", "status", "output", "cursor", "truncated", "timed_out", "cwd"));
    }

    public static Map<String, Object> webSearch() {
        Map<String, Object> image = obj(props(
                "imageUrl", string(),
                "thumbnailUrl", string(),
                "pageUrl", string(),
                "title", string(),
                "sourceDomain", string()
        ), List.of("imageUrl"));
        Map<String, Object> hit = obj(props(
                "title", string(),
                "url", string(),
                "snippet", string(),
                "publishedDate", string(),
                "author", string(),
                "faviconUrl", string(),
                "images", array(image)
        ), List.of("title", "url"));
        Map<String, Object> timeFilter = obj(props(
                "startDate", string(),
                "endDate", string(),
                "applied", bool(),
                "mode", string(),
                "reason", string()
        ), List.of("applied", "mode"));
        Map<String, Object> imageResult = obj(props(
                "requested", bool(),
                "applied", bool(),
                "mode", string(),
                "reason", string()
        ), List.of("requested", "applied", "mode"));
        return obj(props(
                "tool", string(),
                "ok", bool(),
                "query", string(),
                "provider", string(),
                "durationSec", number(),
                "summary", string(),
                "timeFilter", timeFilter,
                "imageResult", imageResult,
                "hits", array(hit),
                "reminder", string()
        ), List.of("tool", "ok", "query", "provider", "hits", "reminder"));
    }

    public static Map<String, Object> webFetch() {
        return obj(props(
                "tool", string(),
                "ok", bool(),
                "url", string(),
                "status", integer(),
                "statusText", string(),
                "bytes", integer(),
                "durationMs", integer(),
                "prompt", string(),
                "fromCache", bool(),
                "contentFormat", nullableString(),
                "contentSource", nullableString(),
                "wordCount", integer(),
                "metadata", object(),
                "content", string(),
                "degraded", bool(),
                "extractError", string(),
                "hint", string()
        ), List.of("tool", "ok", "url", "status", "bytes", "durationMs", "prompt",
                "fromCache", "content", "degraded"));
    }

    public static Map<String, Object> todoWrite() {
        Map<String, Object> task = obj(props(
                "id", string(),
                "subject", string(),
                "status", string(),
                "description", string(),
                "activeForm", string()
        ), List.of("id", "subject", "status"));
        return obj(props(
                "message", string(),
                "oldCount", integer(),
                "newCount", integer(),
                "tasks", array(task)
        ), List.of("message", "oldCount", "newCount", "tasks"));
    }

    public static Map<String, Object> agent() {
        Map<String, Object> textBlock = obj(props(
                "type", string(),
                "text", string()
        ), List.of("type", "text"));
        Map<String, Object> completed = obj(props(
                "status", enumString("completed"),
                "agentId", string(),
                "agentType", string(),
                "description", string(),
                "prompt", string(),
                "content", array(textBlock),
                "totalToolUseCount", integer(),
                "totalDurationMs", integer(),
                "totalTokens", integer()
        ), List.of("status", "agentId", "agentType", "description", "prompt", "content",
                "totalToolUseCount", "totalDurationMs"));
        Map<String, Object> asyncLaunched = obj(props(
                "status", enumString("async_launched"),
                "isAsync", bool(),
                "agentId", string(),
                "agentType", string(),
                "description", string(),
                "prompt", string(),
                "childSessionId", string(),
                "backgroundTaskId", string()
        ), List.of("status", "isAsync", "agentId", "agentType", "description", "prompt",
                "childSessionId", "backgroundTaskId"));
        return oneOf(completed, asyncLaunched);
    }

    public static Map<String, Object> agentList() {
        Map<String, Object> row = obj(props(
                "agentId", string(),
                "description", string(),
                "agentType", string(),
                "status", string(),
                "phase", string(),
                "childSessionId", string(),
                "startedAtMs", integer(),
                "endedAtMs", integer(),
                "errorMsg", string(),
                "canMessage", bool(),
                "canResume", bool()
        ), List.of("agentId", "status", "childSessionId", "startedAtMs", "canMessage", "canResume"));
        return obj(props(
                "callerAgentId", nullableString(),
                "count", integer(),
                "truncated", bool(),
                "agents", array(row),
                "message", string()
        ), List.of("callerAgentId", "count", "truncated", "agents", "message"));
    }

    public static Map<String, Object> taskStop() {
        return obj(props(
                "message", string(),
                "agentId", string(),
                "task_type", string(),
                "command", string()
        ), List.of("message", "agentId", "task_type"));
    }

    public static Map<String, Object> sendMessage() {
        return obj(props(
                "status", enumString("success"),
                "messageId", string(),
                "agentId", string(),
                "delivery", string(),
                "message", string(),
                "taskId", string()
        ), List.of("status", "messageId", "delivery", "message"));
    }

    public static Map<String, Object> askUserQuestion() {
        Map<String, Object> option = obj(props(
                "label", string(),
                "description", string()
        ), List.of("label", "description"));
        Map<String, Object> question = obj(props(
                "question", string(),
                "header", string(),
                "options", array(option),
                "multiSelect", bool()
        ), List.of("question", "header", "options"));
        return obj(props(
                "questions", array(question)
        ), List.of("questions"));
    }

    public static Map<String, Object> skillView() {
        Map<String, Object> linkedFile = obj(props(
                "path", string(),
                "kind", string()
        ), List.of("path"));
        Map<String, Object> document = obj(props(
                "tool", string(),
                "ok", bool(),
                "name", string(),
                "id", nullableString(),
                "description", nullableString(),
                "skillDir", string(),
                "linkedFiles", array(linkedFile),
                "availableScripts", array(string()),
                "content", string()
        ), List.of("tool", "ok", "name", "skillDir", "linkedFiles", "availableScripts", "content"));
        Map<String, Object> linkedFileContent = obj(props(
                "tool", string(),
                "ok", bool(),
                "name", string(),
                "file", string(),
                "content", string(),
                "is_binary", bool(),
                "truncated", bool(),
                "content_hint", string()
        ), List.of("tool", "ok", "name", "file", "content"));
        return anyOf(document, linkedFileContent);
    }

    public static Map<String, Object> skillsSearch() {
        Map<String, Object> item = obj(props(
                "id", string(),
                "name", string(),
                "description", nullableString(),
                "category", nullableString(),
                "tags", array(string()),
                "score", number()
        ), List.of("id", "name", "tags", "score"));
        return obj(props(
                "tool", string(),
                "ok", bool(),
                "items", array(item),
                "total", integer(),
                "hint", string()
        ), List.of("tool", "ok", "items", "total", "hint"));
    }

    private static Map<String, Object> obj(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", Boolean.FALSE);
        return schema;
    }

    private static Map<String, Object> props(Object... pairs) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            properties.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return properties;
    }

    private static Map<String, Object> type(Object type) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        return schema;
    }

    private static Map<String, Object> string() {
        return type("string");
    }

    private static Map<String, Object> nullableString() {
        return type(List.of("string", "null"));
    }

    private static Map<String, Object> integer() {
        return type("integer");
    }

    private static Map<String, Object> nullableInteger() {
        return type(List.of("integer", "string", "null"));
    }

    private static Map<String, Object> number() {
        return type("number");
    }

    private static Map<String, Object> bool() {
        return type("boolean");
    }

    private static Map<String, Object> object() {
        return type("object");
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "array");
        schema.put("items", items);
        return schema;
    }

    private static Map<String, Object> enumString(String... values) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "string");
        schema.put("enum", List.of(values));
        return schema;
    }

    @SafeVarargs
    private static Map<String, Object> anyOf(Map<String, Object>... branches) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("anyOf", List.of(branches));
        return schema;
    }

    @SafeVarargs
    private static Map<String, Object> oneOf(Map<String, Object>... branches) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("oneOf", List.of(branches));
        return schema;
    }
}
