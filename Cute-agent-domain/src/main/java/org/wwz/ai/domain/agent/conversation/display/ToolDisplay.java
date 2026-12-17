package org.wwz.ai.domain.agent.conversation.display;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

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
    record Command(String command,
                   Integer exitCode,
                   String summary,
                   String stdoutTail,
                   String stderrTail,
                   Boolean truncated) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "command";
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
                      String answer) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "deep_search";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Chapter(String chapterId, String title, String summary) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Source(String title, String link, String summary) {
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
    record Artifacts(String summary, List<FileRef> files) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "artifacts";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record FileRef(String name, String path, String mime, Long size) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Mcp(String serverName,
               String toolName,
               String summary,
               String progressText,
               Double progressPercent) implements ToolDisplay {
        @Override
        @JsonProperty("kind")
        public String kind() {
            return "mcp";
        }
    }
}
