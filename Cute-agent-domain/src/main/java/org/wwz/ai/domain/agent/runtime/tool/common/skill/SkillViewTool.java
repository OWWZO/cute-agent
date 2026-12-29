package org.wwz.ai.domain.agent.runtime.tool.common.skill;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillCatalog;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillDescriptor;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillDocument;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillFile;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillFileDescriptor;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillFileNotFoundException;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillLoadException;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillLoader;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPromptIndexBuilder;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRef;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeLayout;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillScriptDefinition;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillScriptDiscoverer;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 加载指定 skill 的完整 SKILL.md 或其附属文件。
 */
@Slf4j
@RequiredArgsConstructor
public class SkillViewTool implements BaseTool {

    public static final String DESCRIPTION =
            "加载指定 skill 的完整 SKILL.md 内容或其附属文件。如果不知道 skill 名称，先使用 skills_search。"
                    + "同一会话内重复加载同一内容时只返回已加载提示，请直接复用之前的读取结果。";
    public static final String ALREADY_LOADED_OBSERVATION =
            "本会话已加载过该 skill，内容未变化，请复用之前的读取结果。";

    private final SkillCatalog skillCatalog;
    private final SkillLoader skillLoader;
    private final SkillRuntimeLayout skillRuntimeLayout;
    private final SkillScriptDiscoverer skillScriptDiscoverer;
    /** 可为 null（测试/极简装配）；null 时使用 SkillPromptIndexBuilder 的默认预算。 */
    private final SkillRuntimeOptions skillRuntimeOptions;
    /** 跨轮「已加载」标记；可为 null（测试/极简装配）。 */
    private SkillViewLoadStateStore loadStateStore;

    public void setLoadStateStore(SkillViewLoadStateStore loadStateStore) {
        this.loadStateStore = loadStateStore;
    }

    @Override
    public String getName() {
        return ToolNameAliases.SKILL_VIEW;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                .outputSchema(ToolOutputSchemas.skillView())
                .build();
    }

    @Override
    public String getDescription() {
        return DESCRIPTION;
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> name = new LinkedHashMap<>();
        name.put("type", "string");
        name.put("description", "要加载的 skill 名称或限定 id，例如 sql-analysis");

        Map<String, Object> filePath = new LinkedHashMap<>();
        filePath.put("type", "string");
        filePath.put("description", "可选。skill 根目录内的相对路径，例如 references/metrics.md");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", name);
        properties.put("file_path", filePath);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", Collections.singletonList("name"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            if (!(input instanceof Map<?, ?> rawInput)) {
                return ToolResultPayload.failureFrom("skill_view 参数格式错误，必须传入对象类型参数。", null);
            }
            String skillName = readName(rawInput);
            if (skillName.isBlank()) {
                return ToolResultPayload.failureFrom("name is required", null);
            }
            // Home 用户技能优先：经 API 读 SKILL.md，新会话即可用（5.8）。
            Object homeResult = tryLoadHomeSkill(skillName, readString(rawInput, "file_path"), context);
            if (homeResult != null) {
                return homeResult;
            }
            SkillRef ref = skillCatalog.resolve(skillName);
            // 禁用集合按注册表规范名存放；必须在 resolve 之后比对，否则 source:name / 相对路径别名可绕过。
            if (isDisabled(ref.name(), context)) {
                return ToolResultPayload.failureFrom(
                        "skill 「" + ref.name() + "」已在本会话关闭，请在能力面板中重新启用。", null);
            }
            String filePath = readString(rawInput, "file_path");
            if (filePath != null && !filePath.isBlank()) {
                String path = filePath.trim();
                return loadWithGuard(ref.name() + "#" + path, () -> loadLinkedFile(ref, path), context);
            }
            return loadWithGuard(ref.name(), () -> loadDocument(ref), context);
        } catch (SkillFileNotFoundException e) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("error", e.getMessage());
            detail.put("available_files", e.getAvailableFiles());
            detail.put("hint", "Use one of the available file paths listed above");
            return ToolResultPayload.failureFrom(e.getMessage(), detail);
        } catch (SkillLoadException e) {
            log.warn("{} skill_view load failed, input={}", requestId(context), input, e);
            return ToolResultPayload.failureFrom(e.getMessage(), null);
        } catch (Exception e) {
            log.error("{} skill_view execute error, input={}", requestId(context), input, e);
            return ToolResultPayload.failureFrom("skill_view execute failed", null);
        }
    }

    private Object tryLoadHomeSkill(String skillName, String filePath, AgentContext context) {
        try {
            if (context == null || context.homeFileClient() == null
                    || !context.homeFileClient().isAvailable()
                    || context.getUserId() == null || context.getUserId().isBlank()
                    || isDisabled(skillName, context)) {
                return null;
            }
            Map<String, Object> skill = context.homeFileClient()
                    .readSkill(context.getUserId(), skillName);
            if (skill == null || skill.isEmpty()
                    || !"home".equals(String.valueOf(skill.get("source")))) {
                return null;
            }
            String content;
            if (filePath != null && !filePath.isBlank()) {
                var read = context.homeFileClient().read(context.getUserId(),
                        "skills/" + skillName + "/" + filePath.trim(), "workspace",
                        org.wwz.ai.domain.agent.adapter.port.HomeFileClient.ReadOptions
                                .bytes(0, 1024 * 1024));
                if (!read.exists()) return null;
                content = read.content() == null ? "" : read.content();
            } else {
                content = String.valueOf(skill.getOrDefault("content", ""));
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tool", ToolNameAliases.SKILL_VIEW);
            data.put("ok", Boolean.TRUE);
            data.put("name", skillName);
            data.put("id", skillName);
            data.put("description", skill.getOrDefault("description", ""));
            data.put("skillDir", "skills/" + skillName);
            data.put("linkedFiles", List.of());
            data.put("availableScripts", List.of());
            data.put("content", content);
            ToolResultPayload payload = ToolResultPayload.fromData(data);
            payload.setModelContent(ToolObservationFormatter.formatContent(
                    ToolNameAliases.SKILL_VIEW, data, false));
            return loadWithGuard(skillName, () -> payload, context);
        } catch (RuntimeException e) {
            log.warn("home skill load failed name={}", skillName, e);
            return null;
        }
    }

    public String promptIndex(AgentContext context) {
        Set<String> disabled = context == null || context.getDisabledSkillNames() == null
                ? Set.of()
                : context.getDisabledSkillNames();
        java.util.List<SkillDescriptor> merged = new ArrayList<>(skillCatalog.list());
        try {
            if (context != null && context.homeFileClient() != null
                    && context.homeFileClient().isAvailable()
                    && context.getUserId() != null && !context.getUserId().isBlank()) {
                java.util.Set<String> seen = new java.util.HashSet<>();
                merged.forEach(d -> seen.add(d.getName()));
                for (Map<String, Object> skill
                        : context.homeFileClient().listSkills(context.getUserId())) {
                    String name = String.valueOf(skill.getOrDefault("name", ""));
                    if (name.isBlank() || seen.contains(name)) continue;
                    merged.add(SkillDescriptor.builder().name(name)
                            .description(String.valueOf(skill.getOrDefault("description", "")))
                            .source("home").build());
                }
            }
        } catch (RuntimeException e) {
            log.warn("home skills prompt index merge failed", e);
        }
        if (skillRuntimeOptions == null) {
            return SkillPromptIndexBuilder.build(merged, disabled);
        }
        return SkillPromptIndexBuilder.build(
                merged,
                disabled,
                skillRuntimeOptions.getPromptIndexMaxChars(),
                skillRuntimeOptions.getPromptIndexDescriptionChars());
    }

    private Object loadDocument(SkillRef ref) {
        SkillDocument document = skillLoader.load(ref);
        SkillDescriptor descriptor = document.getDescriptor();
        String skillName = descriptor.getName();
        String skillDir = skillRuntimeLayout == null
                ? "skills/" + skillName
                : skillRuntimeLayout.dirOf(skillName);
        String content = document.getContent() == null ? "" : document.getContent();
        if (skillRuntimeLayout != null) {
            content = skillRuntimeLayout.render(skillName, content);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", ToolNameAliases.SKILL_VIEW);
        data.put("ok", Boolean.TRUE);
        data.put("name", skillName);
        data.put("id", descriptor.getRef() == null ? null : descriptor.getRef().id());
        data.put("description", descriptor.getDescription());
        data.put("skillDir", skillDir);
        data.put("linkedFiles", toLinkedFileRows(document.getLinkedFiles()));
        data.put("availableScripts", buildScriptSummaries(descriptor, skillDir));
        data.put("content", content);
        ToolResultPayload payload = ToolResultPayload.fromData(data);
        payload.setModelContent(ToolObservationFormatter.formatContent(ToolNameAliases.SKILL_VIEW, data, false));
        return payload;
    }

    private Object loadLinkedFile(SkillRef ref, String filePath) {
        SkillFile file = skillLoader.loadFile(ref, filePath);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", ToolNameAliases.SKILL_VIEW);
        data.put("ok", Boolean.TRUE);
        data.put("name", file.getName());
        data.put("file", file.getPath());
        data.put("content", file.getContent());
        if (file.isBinary()) {
            data.put("is_binary", Boolean.TRUE);
        }
        if (file.isTruncated()) {
            data.put("truncated", Boolean.TRUE);
            data.put("content_hint", "文件过大，仅返回开头部分；请用 workspace_read 分页读取 "
                    + file.getPath());
        }
        ToolResultPayload payload = ToolResultPayload.fromData(data);
        payload.setModelContent(ToolObservationFormatter.formatContent(ToolNameAliases.SKILL_VIEW, data, false));
        return payload;
    }

    /**
     * 同一 Agent 内同 key 单飞：只有占位成功的调用真正加载，并发调用复用它的结果；
     * 顺序重复调用仍按内容 hash 判断，只替换模型可见 observation。
     */
    private Object loadWithGuard(String skillKey, Supplier<Object> loader, AgentContext context) {
        if (loadStateStore == null || context == null) {
            return loader.get();
        }
        CompletableFuture<Object> pending = new CompletableFuture<>();
        CompletableFuture<Object> inFlight = context.reserveSkillViewLoad(skillKey, pending);
        if (inFlight != null) {
            Object shared = awaitSkillViewLoad(inFlight);
            if (shared instanceof ToolResultPayload payload && !Boolean.TRUE.equals(payload.getFailed())) {
                return stubObservation(payload);
            }
            // 对方加载失败或超时：退化为自己加载。
            return loader.get();
        }
        try {
            Object result = applyLoadGuard(loader.get(), skillKey, context);
            pending.complete(result);
            return result;
        } catch (RuntimeException e) {
            pending.completeExceptionally(e);
            throw e;
        } finally {
            context.releaseSkillViewLoad(skillKey, pending);
        }
    }

    private Object applyLoadGuard(Object result, String skillKey, AgentContext context) {
        if (!(result instanceof ToolResultPayload payload)) {
            return result;
        }
        if (Boolean.TRUE.equals(payload.getFailed())) {
            return result;
        }
        Object data = payload.getLlmData();
        Object content = data instanceof Map<?, ?> map ? map.get("content") : data;
        String hash = WorkspaceReadStateStore.sha256Hex(String.valueOf(content));
        if (context.markSkillViewLoaded(skillKey, hash)) {
            return result;
        }
        return stubObservation(payload);
    }

    private static Object awaitSkillViewLoad(CompletableFuture<Object> future) {
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static ToolResultPayload stubObservation(ToolResultPayload payload) {
        return ToolResultPayload.builder()
                // 去重时返回值本身就是提示：落库、下发前端、喂给模型消费同一份数据。
                .toolResult(ALREADY_LOADED_OBSERVATION)
                .llmData(payload.getLlmData())
                .modelContent(ModelContent.text(ALREADY_LOADED_OBSERVATION))
                .failed(payload.getFailed())
                .errorMsg(payload.getErrorMsg())
                .build();
    }

    private List<Map<String, Object>> toLinkedFileRows(List<SkillFileDescriptor> files) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SkillFileDescriptor file : files) {
            if (file == null || file.path() == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("path", file.path());
            row.put("kind", file.kind());
            rows.add(row);
        }
        return rows;
    }

    private List<String> buildScriptSummaries(SkillDescriptor descriptor, String skillDir) {
        if (skillScriptDiscoverer == null || descriptor.getBasePath() == null) {
            return List.of();
        }
        Map<String, SkillScriptDefinition> scripts = skillScriptDiscoverer.discover(descriptor.getBasePath());
        if (scripts == null || scripts.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        String python = skillRuntimeLayout == null ? "python" : skillRuntimeLayout.getPython();
        String dir = skillDir;
        for (SkillScriptDefinition script : scripts.values()) {
            if (script == null) {
                continue;
            }
            String rel = script.getRelativePath() == null ? script.getScriptName() : script.getRelativePath();
            String runtime = script.getRuntime() == null ? "python" : script.getRuntime();
            String example;
            if ("node".equalsIgnoreCase(runtime)) {
                example = "node " + dir + "/" + rel;
            } else if ("shell".equalsIgnoreCase(runtime) || "bash".equalsIgnoreCase(runtime)) {
                example = "bash " + dir + "/" + rel;
            } else if ("powershell".equalsIgnoreCase(runtime)) {
                example = "powershell -File " + dir + "/" + rel;
            } else {
                example = python + " " + dir + "/" + rel;
            }
            String desc = script.getDescription() == null || script.getDescription().isBlank()
                    ? "未提供说明" : script.getDescription();
            lines.add(String.format("- %s | runtime=%s | path=%s | run: %s | %s",
                    script.getScriptName(), runtime, rel, example, desc));
        }
        return lines;
    }

    static String readName(Map<?, ?> rawInput) {
        Object name = rawInput.get("name");
        return name == null ? "" : String.valueOf(name).trim();
    }

    private static String readString(Map<?, ?> rawInput, String key) {
        Object value = rawInput.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private boolean isDisabled(String skillName, AgentContext context) {
        return context != null
                && context.getDisabledSkillNames() != null
                && context.getDisabledSkillNames().contains(skillName);
    }

    private String requestId(AgentContext context) {
        return context == null ? "unknown" : context.getRequestId();
    }
}
