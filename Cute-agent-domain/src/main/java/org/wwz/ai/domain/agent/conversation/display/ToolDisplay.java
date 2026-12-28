package org.wwz.ai.domain.agent.conversation.display;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration;

import java.util.List;

/**
 * 工具卡展示协议。
 *
 * <p>只服务前端工具卡：不进入模型 observation，也不替代账本中的完整
 * {@code tool_result}。每种 {@code kind} 的字段都是封闭集合，前端只按
 * {@code kind} 选择 renderer。</p>
 */
public sealed interface ToolDisplay {

    String kind();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Text(String summary, String text) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "text";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ListView(String summary,
                    String emptyText,
                    String hint,
                    List<ListItem> items,
                    Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "list";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ListItem(String title,
                    String subtitle,
                    String description,
                    String status,
                    String meta) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Schema(String summary,
                  List<SchemaModel> models,
                  List<String> missing,
                  String hint) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "schema";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SchemaModel(String code,
                       String name,
                       List<SchemaColumn> columns,
                       List<SchemaMetric> metrics,
                       List<String> joinHints,
                       List<String> defaultFilters) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SchemaColumn(String id,
                        String name,
                        String type,
                        Boolean metric,
                        String formula,
                        Boolean timeField,
                        String comment) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SchemaMetric(String code, String name, String formula) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Describe(String name,
                    String source,
                    String sourceName,
                    String description,
                    Object parameters) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "describe";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record KeyValue(String summary,
                    List<KeyValueField> fields,
                    String note) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "keyvalue";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record KeyValueField(String label,
                         String value,
                         Boolean mono,
                         String tone) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Table(String summary,
                 List<TableColumn> columns,
                 List<List<String>> rows,
                 Integer rowCount,
                 Boolean truncated,
                 FileRef file,
                 String hint,
                 List<String> planRows) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "table";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TableColumn(String name, String type) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ExecCommand(String command,
                       String output,
                       String sessionId,
                       String status,
                       Integer exitCode,
                       String cwd,
                       Boolean tty,
                       Boolean truncated,
                       Boolean bufferTruncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "exec_command";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record WriteStdin(String sessionId,
                      String commandId,
                      String chars,
                      String output,
                      String status,
                      Integer exitCode,
                      Boolean truncated,
                      Boolean bufferTruncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "write_stdin";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CodeExecution(String source,
                         String workspaceFile,
                         String stdout,
                         String stderr,
                         String result,
                         String status,
                         Boolean truncated,
                         Integer exitCode) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "code_execution";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CodeMode(String source,
                    String workspaceFile,
                    String result,
                    String logs,
                    Integer toolCalls,
                    Integer failedCalls,
                    String status,
                    Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "code_mode";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record HostCli(String tool,
                   List<String> args,
                   String stdout,
                   String stderr,
                   Integer exitCode,
                   String status,
                   Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "host_cli";
        }
    }

    /**
     * workspace_grep / glob / list 的结构化结果。
     *
     * <p>{@code items} 为 null 表示结果还没回来（运行中 / 旧帧），空列表
     * 表示确实无匹配；{@code totalCount} 是截断前的总条数（文件数 /
     * 命中行数 / 目录条目数），{@code matchCount} 是 grep 的总匹配数，
     * {@code truncated} 表示 items 被展示上限或工具自身 limit 截过。
     * 原始 JSON 不再进主层级，前端降到调用详情。</p>
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Search(String mode,
                  String query,
                  String path,
                  List<SearchItem> items,
                  Integer totalCount,
                  Integer matchCount,
                  Boolean truncated) implements ToolDisplay {
        public Search {
            items = items == null ? null : List.copyOf(items);
        }

        @Override
        @JsonProperty("kind")
        public String kind() {
            return "search";
        }
    }

    /** 一条搜索结果：grep content 带行号与命中文本，list 带类型与大小，count 带计数。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SearchItem(String path,
                      Integer line,
                      String text,
                      String type,
                      Long bytes,
                      Integer count) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record WebSearch(String query,
                     Double durationSec,
                     List<WebSearchHit> hits) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "web_search";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record WebSearchHit(String title,
                        String url,
                        String domain,
                        String faviconUrl,
                        String publishedDate,
                        List<String> imageUrls) {
        public WebSearchHit {
            imageUrls = imageUrls == null || imageUrls.isEmpty() ? null : List.copyOf(imageUrls);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record WebFetch(String url, String domain, Long durationMs) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "web_fetch";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Todo(List<TodoStep> steps) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "todo";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TodoStep(String id, String title, String status) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TaskStop(String taskId,
                    String taskType,
                    String command,
                    String message,
                    Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "task_stop";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Message(String to,
                   String summary,
                   String message,
                   String status,
                   String error,
                   String resultMessage) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "message";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PlanGuidance(String markdown) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "plan_guidance";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Plan(String markdown, String planFilePath) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "plan";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AskUser(List<AskQuestion> questions, Boolean autoContinued) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "ask_user";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AskQuestion(String id, String question, String answer) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Skill(String name,
                 String args,
                 String output,
                 Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "skill";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record FileDiff(String path,
                    Integer additions,
                    Integer deletions,
                    String patch,
                    Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "file_diff";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Read(String path, String snippet, String notice) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "read";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Browser(String url,
                   String title,
                   String summary,
                   String command,
                   String output,
                   List<Step> steps) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "browser";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Step(String goal, String status) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DeepSearch(String query,
                      String stage,
                      List<String> queries,
                      List<Chapter> chapters,
                      List<Source> sources,
                      String answer,
                      Boolean chapterStreaming,
                      String stopReason) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "deep_search";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Chapter(String chapterId,
                   String title,
                   String summary,
                   List<DeepSearchIteration> iterations,
                   String stopReason,
                   Integer summaryVersion) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Source(String title,
                  String link,
                  String summary,
                  String faviconUrl,
                  String publishedDate,
                  String author) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Agent(String agentId,
                 String childSessionId,
                 String status,
                 String summary,
                 List<String> activity,
                 Integer totalTokens) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "agent";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Artifacts(String summary,
                     List<FileRef> files,
                     String text,
                     Object parameters) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "artifacts";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record FileRef(String name, String path, String mime, Long size, String url) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Mcp(String serverName,
               String toolName,
               String description,
               Object parameters,
               String result,
               String progressText,
               Double progressPercent,
               Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "mcp";
        }
    }
}
