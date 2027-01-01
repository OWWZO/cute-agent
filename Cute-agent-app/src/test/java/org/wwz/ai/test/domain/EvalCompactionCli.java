package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.wwz.ai.Application;
import org.wwz.ai.domain.agent.memory.CompactionBudget;
import org.wwz.ai.domain.agent.memory.CompactionPrompt;
import org.wwz.ai.domain.agent.memory.SessionContextCompactionService;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.memory.ContextCompactionEvent;
import org.wwz.ai.domain.agent.memory.ContextCompactor;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.infrastructure.cute.service.impl.SessionContextCompactionServiceImpl;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * CompactBench / 内部压缩评测的协议适配入口。
 *
 * <p>只在 CLI 中做 JSON 与 Message 的转换；压缩算法、失败降级和审计仍走生产
 * {@link SessionContextCompactionServiceImpl}。输入来自 stdin，输出写到 stdout。</p>
 */
public final class EvalCompactionCli {

    private EvalCompactionCli() {
    }

    public static void main(String[] args) {
        String springProfile = "eval";
        for (int i = 0; i < args.length; i++) {
            if ("--spring-profile".equals(args[i]) && i + 1 < args.length) {
                springProfile = args[++i];
            }
        }
        if ("dev".equalsIgnoreCase(springProfile) || "prod".equalsIgnoreCase(springProfile)) {
            throw new IllegalArgumentException("compaction eval refuses dev/prod Spring profiles");
        }

        // 手动调用压缩服务；禁用 Agent 自身的自动压缩，避免同一请求二次压缩。
        System.setProperty("autobots.autoagent.compaction.enabled", "false");
        try {
            JSONObject request = JSON.parseObject(
                    new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
            SpringApplication application = new SpringApplication(Application.class);
            application.setWebApplicationType(WebApplicationType.NONE);
            application.setAdditionalProfiles(springProfile);
            try (ConfigurableApplicationContext context = application.run()) {
                JSONObject response = compress(request, context);
                System.out.println(response.toJSONString());
            }
        } catch (Exception e) {
            JSONObject error = new JSONObject();
            error.put("schemaVersion", "1.0");
            error.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            System.out.println(error.toJSONString());
            System.exit(1);
        }
    }

    static JSONObject compress(JSONObject request, ConfigurableApplicationContext context) {
        String sessionId = required(request, "sessionId");
        String requestId = required(request, "requestId");
        List<Message> before = toMessages(request.getJSONArray("messages"));
        if (before.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        CompactionBudget requestedBudget = toBudget(request.getJSONObject("budget"));
        ContextCompactor compactor = new ContextCompactor();
        CompactionBudget budget = request.getBooleanValue("force")
                ? requestedBudget.toBuilder()
                        .contextWindow(Math.max(2, compactor.estimateTokens(before)))
                        .build()
                : requestedBudget;
        SessionContextChainService persistentChain =
                context.getBean(SessionContextChainService.class);
        AtomicReference<ContextCompactionEvent> inserted = new AtomicReference<>();
        boolean persistAudit = request.getBooleanValue("persistAudit");
        SessionContextChainService contextChain = new SessionContextChainService() {
            @Override
            public List<Message> loadReadyMessages(String sid, String currentRequestId) {
                return persistentChain.loadReadyMessages(sid, currentRequestId);
            }

            @Override
            public boolean appendTurnMessages(String sid, String rid, Long runId,
                                              String entryAgent, List<Message> messages) {
                return persistentChain.appendTurnMessages(sid, rid, runId, entryAgent, messages);
            }

            @Override
            public String applyCompaction(String sid, String triggerRequestId, String compactRequestId,
                                          List<Message> original, List<Message> result, String strategy,
                                          int tokensBefore, int tokensAfter, int thresholdTokens,
                                          String modelName, String errorMessage) {
                String summary = null;
                for (Message message : result) {
                    if (message != null && message.getContent() != null
                            && message.getContent().contains(CompactionPrompt.CONTEXT_COMPACTION_PREFIX)) {
                        summary = message.getContent();
                        break;
                    }
                }
                inserted.set(ContextCompactionEvent.builder()
                        .compactionId(compactRequestId)
                        .sessionId(sid)
                        .triggerRequestId(triggerRequestId)
                        .compactRequestId(compactRequestId)
                        .strategy(strategy)
                        .status(ContextCompactionEvent.STATUS_COMPLETED)
                        .summaryText(summary)
                        .tokensBefore(tokensBefore)
                        .tokensAfter(tokensAfter)
                        .thresholdTokens(thresholdTokens)
                        .errorMessage(errorMessage)
                        .build());
                return persistAudit
                        ? persistentChain.applyCompaction(sid, triggerRequestId, compactRequestId,
                                original, result, strategy, tokensBefore, tokensAfter,
                                thresholdTokens, modelName, errorMessage)
                        : compactRequestId;
            }

            @Override
            public void recordCompactionFailure(String sid, String triggerRequestId, String strategy,
                                                int tokensBefore, int thresholdTokens,
                                                String errorMessage) {
                inserted.set(ContextCompactionEvent.builder()
                        .sessionId(sid)
                        .triggerRequestId(triggerRequestId)
                        .strategy(strategy)
                        .status(ContextCompactionEvent.STATUS_FAILED)
                        .tokensBefore(tokensBefore)
                        .tokensAfter(tokensBefore)
                        .thresholdTokens(thresholdTokens)
                        .errorMessage(errorMessage)
                        .build());
                if (persistAudit) {
                    persistentChain.recordCompactionFailure(sid, triggerRequestId, strategy,
                            tokensBefore, thresholdTokens, errorMessage);
                }
            }
        };

        SessionContextCompactionService service =
                new SessionContextCompactionServiceImpl(
                        context.getBeanProvider(CuteRuntimeDependencies.class),
                        contextChain,
                        budget,
                        null) {
                    @Override
                    protected CompactionBudget resolveBudget() {
                        return budget;
                    }
                };
        List<Message> after = service.applyIfNeeded(
                sessionId,
                requestId,
                before);
        ContextCompactionEvent event = inserted.get();
        String summary = compactSummary(after);
        String summaryBody = checkpointBody(summary);

        JSONObject response = new JSONObject();
        response.put("schemaVersion", "1.0");
        response.put("sessionId", sessionId);
        response.put("requestId", requestId);
        response.put("messages", toJson(after));
        response.put("compactionTriggered", event != null);
        response.put("eventId", event == null || event.getCompactionId() == null
                ? null
                : "compaction:" + event.getCompactionId());
        response.put("status", event == null ? "not-triggered" : statusName(event.getStatus()));
        response.put("strategy", event == null ? "none" : event.getStrategy());
        response.put("failureReason", event == null ? null : event.getErrorMessage());
        response.put("beforeTokens", event == null
                ? compactor.estimateTokens(before)
                : event.getTokensBefore());
        response.put("afterTokens", event == null
                ? compactor.estimateTokens(after)
                : event.getTokensAfter());
        response.put("summaryText", summaryBody);
        response.put("summaryHash", summaryBody == null ? null : "sha256:" + sha256(summaryBody));
        return response;
    }

    static List<Message> toMessages(JSONArray rows) {
        if (rows == null) {
            return List.of();
        }
        List<Message> messages = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String role = required(row, "role").trim().toUpperCase(Locale.ROOT);
            messages.add(Message.builder()
                    .role(RoleType.valueOf(role))
                    .content(row.getString("content"))
                    .reasoningContent(row.getString("reasoningContent"))
                    .modelContent(modelContentFromJson(row.get("modelContent")))
                    .toolCallId(row.getString("toolCallId"))
                    .toolCalls(toToolCalls(row.getJSONArray("toolCalls")))
                    .modelOnly(row.getBoolean("modelOnly"))
                    .originMessageKey(row.getString("originMessageKey"))
                    .build());
        }
        return List.copyOf(messages);
    }

    static JSONArray toJson(List<Message> messages) {
        JSONArray rows = new JSONArray();
        if (messages == null) {
            return rows;
        }
        for (Message message : messages) {
            if (message == null) {
                continue;
            }
            JSONObject row = new JSONObject();
            row.put("role", message.getRole() == null
                    ? null
                    : message.getRole().name().toLowerCase(Locale.ROOT));
            row.put("content", message.getContent());
            row.put("reasoningContent", message.getReasoningContent());
            row.put("modelContent", message.getModelContent() == null
                    ? null
                    : message.getModelContent().toJsonList());
            row.put("toolCallId", message.getToolCallId());
            row.put("toolCalls", toolCallsToJson(message.getToolCalls()));
            row.put("modelOnly", message.getModelOnly());
            row.put("originMessageKey", message.getOriginMessageKey());
            rows.add(row);
        }
        return rows;
    }

    private static ModelContent modelContentFromJson(Object raw) {
        if (raw == null) {
            return null;
        }
        return raw instanceof String text
                ? ModelContent.fromJson(text)
                : ModelContent.fromJson(JSON.toJSONString(raw));
    }

    static CompactionBudget toBudget(JSONObject raw) {
        CompactionBudget defaults = CompactionBudget.defaults();
        if (raw == null) {
            raw = new JSONObject();
        }
        return defaults.toBuilder()
                .enabled(bool(raw, "enabled", defaults.isEnabled()))
                .llmEnabled(bool(raw, "llmEnabled", defaults.isLlmEnabled()))
                .microEnabled(bool(raw, "microEnabled", defaults.isMicroEnabled()))
                .sessionMemoryEnabled(bool(
                        raw, "sessionMemoryEnabled", defaults.isSessionMemoryEnabled()))
                .contextWindow(integer(raw, "contextWindow", defaults.getContextWindow()))
                .thresholdPercent(decimal(
                        raw, "thresholdPercent", defaults.getThresholdPercent()))
                .keepMinTokens(integer(raw, "keepMinTokens", defaults.getKeepMinTokens()))
                .keepMinTextMessages(integer(
                        raw, "keepMinTextMessages", defaults.getKeepMinTextMessages()))
                .keepMaxTokens(integer(raw, "keepMaxTokens", defaults.getKeepMaxTokens()))
                .maxConsecutiveFailures(integer(
                        raw, "maxConsecutiveFailures", defaults.getMaxConsecutiveFailures()))
                .temperature(decimal(raw, "temperature", defaults.getTemperature()))
                .messageContentCharLimit(integer(
                        raw, "messageContentCharLimit", defaults.getMessageContentCharLimit()))
                .summaryTargetRatio(decimal(
                        raw, "summaryTargetRatio", defaults.getSummaryTargetRatio()))
                .protectFirstN(integer(raw, "protectFirstN", defaults.getProtectFirstN()))
                .protectLastN(integer(raw, "protectLastN", defaults.getProtectLastN()))
                .contentMaxChars(integer(
                        raw, "contentMaxChars", defaults.getContentMaxChars()))
                .contentHeadChars(integer(
                        raw, "contentHeadChars", defaults.getContentHeadChars()))
                .contentTailChars(integer(
                        raw, "contentTailChars", defaults.getContentTailChars()))
                .summaryInputMaxChars(integer(
                        raw, "summaryInputMaxChars", defaults.getSummaryInputMaxChars()))
                .summarizerTimeoutSeconds(integer(
                        raw,
                        "summarizerTimeoutSeconds",
                        defaults.getSummarizerTimeoutSeconds()))
                .microKeepRecentToolResults(integer(
                        raw,
                        "microKeepRecentToolResults",
                        defaults.getMicroKeepRecentToolResults()))
                .microToolResultMaxChars(integer(
                        raw,
                        "microToolResultMaxChars",
                        defaults.getMicroToolResultMaxChars()))
                .midRunEnabled(false)
                .persistProjection(false)
                .auditEnabled(true)
                .build();
    }

    static String compactSummary(List<Message> messages) {
        ContextCompactor compactor = new ContextCompactor();
        if (messages == null) {
            return null;
        }
        for (Message message : messages) {
            if (compactor.isCompactSummaryMessage(message)) {
                return message.getContent();
            }
        }
        return null;
    }

    static String checkpointBody(String handoff) {
        if (handoff == null) {
            return null;
        }
        String body = CompactionPrompt.unwrapHandoffBody(handoff);
        int heading = body.indexOf("## ");
        return heading > 0 ? body.substring(heading).trim() : body;
    }

    private static List<ToolCall> toToolCalls(JSONArray rows) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        List<ToolCall> calls = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            JSONObject function = row.getJSONObject("function");
            calls.add(ToolCall.builder()
                    .id(row.getString("id"))
                    .type(row.getString("type"))
                    .function(function == null
                            ? null
                            : ToolCall.Function.builder()
                            .name(function.getString("name"))
                            .arguments(function.getString("arguments"))
                            .build())
                    .build());
        }
        return List.copyOf(calls);
    }

    private static JSONArray toolCallsToJson(List<ToolCall> calls) {
        JSONArray rows = new JSONArray();
        if (calls == null) {
            return rows;
        }
        for (ToolCall call : calls) {
            if (call == null) {
                continue;
            }
            JSONObject row = new JSONObject();
            row.put("id", call.getId());
            row.put("type", call.getType());
            if (call.getFunction() != null) {
                JSONObject function = new JSONObject();
                function.put("name", call.getFunction().getName());
                function.put("arguments", call.getFunction().getArguments());
                row.put("function", function);
            }
            rows.add(row);
        }
        return rows;
    }

    private static boolean bool(JSONObject raw, String key, boolean fallback) {
        return raw.containsKey(key) ? raw.getBooleanValue(key) : fallback;
    }

    private static int integer(JSONObject raw, String key, int fallback) {
        return raw.containsKey(key) ? raw.getIntValue(key) : fallback;
    }

    private static double decimal(JSONObject raw, String key, double fallback) {
        return raw.containsKey(key) ? raw.getDoubleValue(key) : fallback;
    }

    private static String required(JSONObject row, String key) {
        String value = row == null ? null : row.getString(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must not be blank");
        }
        return value;
    }

    private static String statusName(String status) {
        if (status == null) {
            return "unknown";
        }
        return ContextCompactionEvent.STATUS_COMPLETED.equals(status) ? "success" : "failed";
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("sha256 unavailable", e);
        }
    }
}
