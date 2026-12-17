package org.wwz.ai.domain.agent.conversation.display;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.serializer.SerializerFeature;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工具结果 → 前端展示事实的唯一投影器。
 *
 * <p>只读 {@code toolName/input/toolResult/artifacts/stage}，不读
 * {@code llmObservation}；输出字段是封闭集合，不会把内部传输字段透传到卡片。</p>
 */
public final class ToolDisplayProjector {

    private static final int MAX_TEXT = 16_000;
    private static final int MAX_SNIPPET = 4_000;
    private static final int MAX_PATCH = 12_000;
    private static final int TAIL_LINES = 12;
    private static final int MAX_FILES = 50;
    private static final int MAX_STEPS = 30;
    private static final int MAX_QUERIES = 20;
    private static final int MAX_CHAPTERS = 40;
    private static final int MAX_SOURCES = 30;

    private static final Set<String> READ_TOOLS = Set.of("workspace_read", "read");
    private static final Set<String> WRITE_TOOLS = Set.of(
            "workspace_edit", "workspace_write", "edit", "write", "multi_edit"
    );
    private static final Set<String> COMMAND_TOOLS = Set.of(
            "bash", "host_cli", "code_execution", "code_mode", "execute", "shell"
    );
    private static final Set<String> ARTIFACT_TOOLS = Set.of(
            "image_generation", "image_generation_tool", "image_ocr", "canvas_publish",
            "run_sql", "code_interpreter", "data_analysis", "document_generate"
    );
    private static final Set<String> AGENT_DISPATCH_TOOLS = Set.of("agent", "task");
    private static final String SEND_MESSAGE_TOOL = "sendmessage";
    private static final String RESUMED_BACKGROUND = "resumed_background";
    private static final Set<String> BROWSER_TOOLS = Set.of(
            "browser", "agent_browser", "code_mode.browser"
    );
    private static final Set<String> ENVELOPE_KEYS = Set.of(
            "ok", "tool", "requestId", "sessionId", "toolCallId", "duration", "duration_ms"
    );
    private static final Set<String> FILE_CONTAINER_KEYS = Set.of(
            "files", "produced_files", "fileInfo", "artifactRefs", "fileRefs", "filesInfo"
    );
    private static final Set<String> FILE_URL_KEYS = Set.of(
            "url", "previewUrl", "downloadUrl", "domainUrl", "ossUrl"
    );

    private ToolDisplayProjector() {
    }

    public record Projection(ToolDisplay display, String text, boolean truncated) {
    }

    public static Projection project(String toolName,
                                     Object input,
                                     Object result,
                                     Object artifacts,
                                     Map<String, Object> stage,
                                     boolean running,
                                     boolean failed) {
        String name = StringUtils.defaultString(toolName).trim();
        String normalized = normalize(name);
        Map<String, Object> inputMap = firstNonNull(asMap(input));
        Map<String, Object> resultMap = firstNonNull(asMap(result));
        Map<String, Object> stageMap = stage == null ? Map.of() : stage;

        String text = cleanOutput(result);
        boolean truncated = text.length() > MAX_TEXT;
        if (truncated) {
            text = text.substring(0, MAX_TEXT);
        }

        ToolDisplay display;
        if (StringUtils.isBlank(name)) {
            display = new ToolDisplay.Text("", text);
        } else if (name.startsWith("mcp__")) {
            display = mcp(name, resultMap, text);
        } else if ("deep_search".equals(normalized)) {
            display = deepSearch(inputMap, resultMap, stageMap, running, text);
        } else if (BROWSER_TOOLS.contains(normalized)
                || normalized.startsWith("code_mode.browser")) {
            display = browser(resultMap, stageMap, text);
        } else if (READ_TOOLS.contains(normalized)) {
            ToolDisplay.Read read = read(inputMap, resultMap, text);
            display = read == null
                    ? new ToolDisplay.Text(text.isEmpty() ? "读取文件" : firstLine(text), text)
                    : read;
        } else if (WRITE_TOOLS.contains(normalized)) {
            display = fileDiff(inputMap, resultMap, text, truncated);
        } else if (COMMAND_TOOLS.contains(normalized)) {
            display = command(inputMap, resultMap, text);
        } else if (AGENT_DISPATCH_TOOLS.contains(normalized)) {
            ToolDisplay agent = agentDispatch(
                    inputMap, resultMap, statusValue(resultMap, running, failed), failed);
            display = agent == null
                    ? new ToolDisplay.Text(summary(resultMap, text), text)
                    : agent;
        } else if (SEND_MESSAGE_TOOL.equals(normalized)) {
            ToolDisplay agent = sendMessageResume(
                    inputMap, resultMap, statusValue(resultMap, running, failed), failed);
            display = agent == null
                    ? new ToolDisplay.Text(summary(resultMap, text), text)
                    : agent;
        } else if (ARTIFACT_TOOLS.contains(normalized)) {
            display = artifacts(artifacts, resultMap, text);
        } else {
            display = new ToolDisplay.Text(summary(resultMap, text), text);
        }
        return new Projection(display, text, truncated);
    }

    private static Map<String, Object> firstNonNull(Map<String, Object> value) {
        return value == null ? new LinkedHashMap<>() : value;
    }

    private static ToolDisplay.Text text(String summary, String text) {
        return new ToolDisplay.Text(summary, text);
    }

    private static ToolDisplay.Read read(Map<String, Object> input,
                                         Map<String, Object> result,
                                         String text) {
        String path = firstText(
                result.get("path"),
                result.get("filePath"),
                input.get("path"),
                input.get("file_path")
        );
        String content = firstText(result.get("content"), result.get("text"));
        String message = firstText(result.get("message"), result.get("notice"));
        String snippet = content == null ? null : cap(content, MAX_SNIPPET);
        String notice = snippet == null ? message : null;
        if (path == null && snippet == null && notice == null) {
            return null;
        }
        return new ToolDisplay.Read(path, snippet, notice);
    }

    private static ToolDisplay fileDiff(Map<String, Object> input,
                                        Map<String, Object> result,
                                        String text,
                                        boolean truncated) {
        String path = firstText(
                result.get("path"),
                result.get("filePath"),
                input.get("path"),
                input.get("file_path")
        );
        String patch = firstText(result.get("diff"), result.get("patch"));
        if (patch == null) {
            patch = syntheticWritePatch(path, input, result);
        }
        if (patch == null && path == null) {
            return text(summary(result, text), text);
        }
        int additions = number(result.get("additions"), result.get("added"));
        int deletions = number(result.get("deletions"), result.get("removed"));
        if (additions == 0 && deletions == 0 && patch != null) {
            for (String line : patch.split("\n")) {
                if (line.startsWith("+") && !line.startsWith("+++")) {
                    additions++;
                } else if (line.startsWith("-") && !line.startsWith("---")) {
                    deletions++;
                }
            }
        }
        boolean patchTruncated = truncated
                || (patch != null && patch.length() > MAX_PATCH);
        if (patch != null && patch.length() > MAX_PATCH) {
            patch = patch.substring(0, MAX_PATCH);
        }
        return new ToolDisplay.FileDiff(path, additions, deletions, patch, patchTruncated);
    }

    private static String syntheticWritePatch(String path,
                                              Map<String, Object> input,
                                              Map<String, Object> result) {
        if (path == null) {
            return null;
        }
        String content = firstText(
                input.get("content"), input.get("contents"), input.get("text"), result.get("content")
        );
        if (content == null) {
            return null;
        }
        String[] lines = content.split("\n", -1);
        StringBuilder patch = new StringBuilder();
        patch.append("--- a/").append(path).append('\n');
        patch.append("+++ b/").append(path).append('\n');
        patch.append("@@ -0,0 +1,").append(lines.length).append(" @@\n");
        for (String line : lines) {
            patch.append('+').append(line).append('\n');
        }
        return patch.toString();
    }

    private static ToolDisplay command(Map<String, Object> input,
                                       Map<String, Object> result,
                                       String text) {
        String command = firstText(
                input.get("command"), input.get("cmd"), input.get("script"), result.get("command")
        );
        String stdout = firstText(result.get("stdout"), result.get("output"));
        String stderr = firstText(result.get("stderr"), result.get("error"));
        Integer exitCode = integer(result.get("exit_code"), result.get("exitCode"));
        boolean truncated = bool(result.get("truncated")) || bool(result.get("timed_out"));
        String summary = command == null ? summary(result, text) : firstLine(command);
        if (summary == null) {
            summary = "命令执行";
        }
        return new ToolDisplay.Command(
                command,
                exitCode,
                summary,
                tail(stdout),
                tail(stderr),
                truncated ? Boolean.TRUE : null
        );
    }

    private static ToolDisplay browser(Map<String, Object> result,
                                       Map<String, Object> stage,
                                       String text) {
        Map<String, Object> source = stage.isEmpty() ? result : merge(result, stage);
        String url = firstText(source.get("url"), source.get("currentUrl"), source.get("pageUrl"));
        String title = firstText(source.get("title"), source.get("pageTitle"));
        String summary = firstText(source.get("summary"), source.get("action"), source.get("message"));
        if (summary == null) {
            summary = summary(result, text);
        }
        List<ToolDisplay.Step> steps = new ArrayList<>();
        for (Map<String, Object> item : listOfMaps(source.get("steps"))) {
            String goal = firstText(item.get("goal"), item.get("action"), item.get("description"));
            if (goal == null) {
                continue;
            }
            steps.add(new ToolDisplay.Step(goal, firstText(item.get("status"))));
            if (steps.size() >= MAX_STEPS) {
                break;
            }
        }
        if (url == null && title == null && summary == null && steps.isEmpty()) {
            return text(text.isEmpty() ? "浏览器操作" : firstLine(text), text);
        }
        return new ToolDisplay.Browser(url, title, summary, steps.isEmpty() ? null : steps);
    }

    private static ToolDisplay deepSearch(Map<String, Object> input,
                                          Map<String, Object> result,
                                          Map<String, Object> stage,
                                          boolean running,
                                          String text) {
        Map<String, Object> search = asMap(stage.get("searchResult"));
        List<String> queries = stringList(
                search == null ? null : search.get("query"),
                stage.get("queries")
        );
        String query = firstText(input.get("query"), stage.get("query"));
        if (query == null && !queries.isEmpty()) {
            query = queries.get(0);
        }
        String stageType = firstText(stage.get("messageType"), result.get("messageType"));
        if (stageType == null) {
            stageType = running ? "extend" : "report";
        }
        List<ToolDisplay.Chapter> chapters = chapters(stage.get("chapters"));
        List<ToolDisplay.Source> sources = sources(
                search == null ? stage.get("docs") : search.get("docs"),
                staffDocs(stage.get("searchResult"))
        );
        String answer = firstText(stage.get("answer"), result.get("answer"), result.get("report"));
        if (query == null && answer == null && chapters.isEmpty() && sources.isEmpty()) {
            return text(text.isEmpty() ? "深度搜索" : firstLine(text), text);
        }
        return new ToolDisplay.DeepSearch(
                query,
                stageType,
                queries.isEmpty() ? null : queries,
                chapters.isEmpty() ? null : chapters,
                sources.isEmpty() ? null : sources,
                answer
        );
    }

    private static Object staffDocs(Object searchResult) {
        Map<String, Object> search = asMap(searchResult);
        return search == null ? null : search.get("docs");
    }

    private static List<ToolDisplay.Chapter> chapters(Object raw) {
        List<ToolDisplay.Chapter> chapters = new ArrayList<>();
        if (raw instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                addChapter(chapters, asMap(value));
            }
        } else {
            for (Map<String, Object> item : listOfMaps(raw)) {
                addChapter(chapters, item);
            }
        }
        return chapters;
    }

    private static void addChapter(List<ToolDisplay.Chapter> chapters, Map<String, Object> item) {
        if (item == null || chapters.size() >= MAX_CHAPTERS) {
            return;
        }
        String title = firstText(item.get("title"), item.get("chapterTitle"));
        String summary = firstText(item.get("summary"), item.get("content"), item.get("chapterSummary"));
        if (title == null && summary == null) {
            return;
        }
        chapters.add(new ToolDisplay.Chapter(
                firstText(item.get("chapterId"), item.get("id")),
                title,
                summary
        ));
    }

    private static List<ToolDisplay.Source> sources(Object... rawValues) {
        List<ToolDisplay.Source> sources = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            for (Map<String, Object> item : listOfMaps(raw)) {
                addSource(sources, seen, item);
                if (sources.size() >= MAX_SOURCES) {
                    return sources;
                }
            }
        }
        return sources;
    }

    private static void addSource(List<ToolDisplay.Source> sources,
                                  Set<String> seen,
                                  Map<String, Object> item) {
        String link = firstText(item.get("link"), item.get("url"));
        String title = firstText(item.get("title"), item.get("name"));
        if (title == null && link == null) {
            return;
        }
        String key = StringUtils.defaultString(link) + "|" + StringUtils.defaultString(title);
        if (!seen.add(key)) {
            return;
        }
        sources.add(new ToolDisplay.Source(
                title,
                link,
                firstText(item.get("summary"), item.get("content"), item.get("snippet"))
        ));
    }

    private static ToolDisplay agent(Map<String, Object> input,
                                     Map<String, Object> result,
                                     String status) {
        String summary = contentText(result.get("content"));
        if (summary == null) {
            summary = firstText(result.get("summary"), result.get("message"), input.get("description"));
        }
        List<String> activity = stringList(result.get("progressLines"), result.get("activity"));
        Integer tokens = integer(result.get("totalTokens"), result.get("subagent_tokens"));
        return new ToolDisplay.Agent(
                firstText(result.get("agentId")),
                firstText(result.get("childSessionId")),
                status,
                summary,
                activity.isEmpty() ? null : activity,
                tokens
        );
    }

    private static ToolDisplay agentDispatch(Map<String, Object> input,
                                             Map<String, Object> result,
                                             String status,
                                             boolean failed) {
        String childSessionId = firstText(result.get("childSessionId"));
        String agentId = firstText(result.get("agentId"));
        if (childSessionId == null
                && (failed || agentId == null || failedResult(result))) {
            return null;
        }
        return agent(input, result, status);
    }

    private static ToolDisplay sendMessageResume(Map<String, Object> input,
                                                 Map<String, Object> result,
                                                 String status,
                                                 boolean failed) {
        if (failed || failedResult(result) || firstText(result.get("agentId")) == null) {
            return null;
        }
        String delivery = firstText(result.get("delivery"));
        boolean resumed = delivery != null
                ? RESUMED_BACKGROUND.equalsIgnoreCase(delivery)
                : bool(result.get("resumed"))
                        || bool(result.get("isAsync"))
                        || "async_launched".equalsIgnoreCase(firstText(result.get("status")));
        return resumed ? agent(input, result, status) : null;
    }

    private static boolean failedResult(Map<String, Object> result) {
        String status = firstText(result.get("status"));
        return "failed".equalsIgnoreCase(status)
                || "rejected".equalsIgnoreCase(status)
                || "error".equalsIgnoreCase(status);
    }

    private static ToolDisplay artifacts(Object artifacts,
                                         Map<String, Object> result,
                                         String text) {
        List<ToolDisplay.FileRef> files = fileRefs(
                artifacts,
                result.get("artifactRefs"),
                result.get("files"),
                result.get("produced_files"),
                result.get("fileInfo"),
                result.get("fileRefs")
        );
        if (files.isEmpty()) {
            return text(summary(result, text), text);
        }
        String summary = files.size() == 1
                ? StringUtils.defaultIfBlank(files.get(0).name(), "1 个文件")
                : files.size() + " 个文件";
        return new ToolDisplay.Artifacts(summary, files);
    }

    private static ToolDisplay mcp(String name, Map<String, Object> result, String text) {
        String body = name.substring("mcp__".length());
        int index = body.indexOf("__");
        String server = index > 0 ? body.substring(0, index) : body;
        String tool = index > 0 ? body.substring(index + 2) : "";
        String progressText = firstText(result.get("progressText"), result.get("progress"));
        Double percent = decimal(result.get("progressPercent"), result.get("percent"));
        return new ToolDisplay.Mcp(
                server,
                tool,
                summary(result, text),
                progressText,
                percent
        );
    }

    private static List<ToolDisplay.FileRef> fileRefs(Object... rawValues) {
        List<ToolDisplay.FileRef> files = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            for (Map<String, Object> item : listOfMaps(raw)) {
                String name = firstText(item.get("fileName"), item.get("name"), item.get("title"));
                String path = firstText(item.get("relativePath"), item.get("path"));
                if (name == null && path == null) {
                    continue;
                }
                if (name == null) {
                    name = baseName(path);
                }
                String key = StringUtils.defaultString(path) + "|" + name;
                if (!seen.add(key)) {
                    continue;
                }
                files.add(new ToolDisplay.FileRef(
                        name,
                        path,
                        firstText(item.get("mimeType"), item.get("mime"), item.get("type")),
                        longNumber(item.get("fileSize"), item.get("size"))
                ));
                if (files.size() >= MAX_FILES) {
                    return files;
                }
            }
        }
        return files;
    }

    private static String cleanOutput(Object result) {
        if (result == null) {
            return "";
        }
        Object normalized = result;
        if (result instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                return text.toString();
            }
            try {
                normalized = JSON.parse(trimmed);
            } catch (RuntimeException ignored) {
                return text.toString();
            }
        } else if (!(result instanceof Map<?, ?>) && !(result instanceof List<?>)) {
            try {
                normalized = JSON.toJSON(result);
            } catch (RuntimeException ignored) {
                return String.valueOf(result);
            }
        }
        Object sanitized = sanitize(normalized, null);
        if (sanitized instanceof Map<?, ?> map && map.isEmpty()) {
            return "";
        }
        return JSON.toJSONString(sanitized, SerializerFeature.PrettyFormat);
    }

    private static Object sanitize(Object value, String parentKey) {
        if (value instanceof Map<?, ?> map) {
            boolean fileContainer = parentKey != null && FILE_CONTAINER_KEYS.contains(parentKey);
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key == null) {
                    return;
                }
                String name = String.valueOf(key);
                if (ENVELOPE_KEYS.contains(name)) {
                    return;
                }
                if (fileContainer && FILE_URL_KEYS.contains(name)) {
                    return;
                }
                copy.put(name, sanitize(item, name));
            });
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(sanitize(item, parentKey));
            }
            return copy;
        }
        return value;
    }

    private static String summary(Map<String, Object> result, String text) {
        if (result != null) {
            String direct = firstText(
                    result.get("summary"),
                    result.get("message"),
                    result.get("content"),
                    result.get("answer"),
                    result.get("result"),
                    result.get("text")
            );
            if (direct != null) {
                return firstLine(direct);
            }
        }
        return text == null || text.isBlank() ? "" : firstLine(text);
    }

    private static String statusValue(Map<String, Object> result,
                                      boolean running,
                                      boolean failed) {
        String status = firstText(result.get("status"));
        if (status != null) {
            return status;
        }
        if (failed) {
            return "failed";
        }
        return running ? "running" : "completed";
    }

    private static Map<String, Object> merge(Map<String, Object> left,
                                             Map<String, Object> right) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (left != null) {
            merged.putAll(left);
        }
        if (right != null) {
            merged.putAll(right);
        }
        return merged;
    }

    private static Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    copy.put(String.valueOf(key), value);
                }
            });
            return copy;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (!trimmed.startsWith("{")) {
                return null;
            }
            try {
                Object parsed = JSON.parse(trimmed);
                return parsed instanceof Map<?, ?> ? asMap(parsed) : null;
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (raw == null || raw instanceof Number || raw instanceof Boolean || raw instanceof Enum<?>) {
            return null;
        }
        try {
            Object converted = JSON.toJSON(raw);
            return converted instanceof Map<?, ?> ? asMap(converted) : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<Map<String, Object>> listOfMaps(Object raw) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> item = asMap(map);
            if (item != null) {
                items.add(item);
            }
            return items;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                try {
                    return listOfMaps(JSON.parse(trimmed));
                } catch (RuntimeException ignored) {
                    return items;
                }
            }
            return items;
        }
        if (!(raw instanceof List<?> list)) {
            return items;
        }
        for (Object value : list) {
            if (value instanceof Map<?, ?>) {
                Map<String, Object> item = asMap(value);
                if (item != null) {
                    items.add(item);
                }
            } else if (value != null
                    && !(value instanceof CharSequence)
                    && !(value instanceof Number)
                    && !(value instanceof Boolean)) {
                Map<String, Object> item = asMap(value);
                if (item != null) {
                    items.add(item);
                }
            }
        }
        return items;
    }

    private static List<String> stringList(Object... rawValues) {
        List<String> values = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            if (raw == null) {
                continue;
            }
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    addString(values, seen, item);
                }
            } else {
                addString(values, seen, raw);
            }
            if (values.size() >= MAX_QUERIES) {
                break;
            }
        }
        return values;
    }

    private static void addString(List<String> values, Set<String> seen, Object raw) {
        if (raw == null) {
            return;
        }
        String value = String.valueOf(raw).trim();
        if (value.isEmpty() || !seen.add(value)) {
            return;
        }
        values.add(value);
    }

    private static String contentText(Object content) {
        if (content instanceof String text) {
            return text.isBlank() ? null : text;
        }
        if (!(content instanceof List<?> blocks)) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Object block : blocks) {
            if (block instanceof String text && !text.isBlank()) {
                parts.add(text);
            } else if (block instanceof Map<?, ?> map) {
                String text = firstText(map.get("text"));
                if (text != null) {
                    parts.add(text);
                }
            }
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) {
                return text;
            }
        }
        return null;
    }

    private static String firstLine(String value) {
        if (value == null) {
            return null;
        }
        int newline = value.indexOf('\n');
        String line = newline < 0 ? value : value.substring(0, newline);
        line = line.trim();
        return line.isEmpty() ? null : cap(line, 160);
    }

    private static String tail(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String[] lines = value.replace("\r\n", "\n").split("\n", -1);
        int start = Math.max(0, lines.length - TAIL_LINES);
        return String.join("\n", java.util.Arrays.copyOfRange(lines, start, lines.length));
    }

    private static String cap(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String baseName(String path) {
        if (path == null) {
            return null;
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static int number(Object... values) {
        Integer value = integer(values);
        return value == null ? 0 : value;
    }

    private static Integer integer(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number) {
                return number.intValue();
            }
            if (value instanceof CharSequence text) {
                try {
                    return (int) Double.parseDouble(text.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 继续下一个候选。
                }
            }
        }
        return null;
    }

    private static Long longNumber(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value instanceof CharSequence text) {
                try {
                    return Long.parseLong(text.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 继续下一个候选。
                }
            }
        }
        return null;
    }

    private static Double decimal(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number) {
                return number.doubleValue();
            }
            if (value instanceof CharSequence text) {
                try {
                    return Double.parseDouble(text.toString().trim());
                } catch (NumberFormatException ignored) {
                    // 继续下一个候选。
                }
            }
        }
        return null;
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && "true".equalsIgnoreCase(String.valueOf(value));
    }

    private static String normalize(String toolName) {
        return StringUtils.defaultString(toolName).trim().toLowerCase(Locale.ROOT);
    }
}
