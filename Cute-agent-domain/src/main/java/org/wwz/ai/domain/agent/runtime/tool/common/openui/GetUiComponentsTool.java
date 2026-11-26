package org.wwz.ai.domain.agent.runtime.tool.common.openui;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * openui-lang 扩展组件目录查询工具。
 *
 * <p>常驻提示词里只有 15 个核心组件；需要 Map、Svg、HtmlView 这类扩展组件时，
 * 模型先调用本工具拿到完整签名再写程序块。只读，无副作用。</p>
 */
@Slf4j
public class GetUiComponentsTool implements BaseTool {

    public static final String ALREADY_LOADED_OBSERVATION =
            "本会话已加载过 OpenUI 组件目录，内容未变化，请复用之前的目录。";

    private final OpenUiCatalogLoadStateStore loadStateStore;

    public GetUiComponentsTool() {
        this(new OpenUiCatalogLoadStateStore());
    }

    public GetUiComponentsTool(OpenUiCatalogLoadStateStore loadStateStore) {
        this.loadStateStore = loadStateStore;
    }

    @Override
    public String getName() {
        return OpenUiToolNames.GET_UI_COMPONENTS;
    }

    @Override
    public String getDescription() {
        return "Return the openui-lang component and @function catalog beyond the core set in your system prompt. "
                + "Call it before writing an openui-lang block that needs Map, Svg, HtmlView, Chart variants, "
                + "form controls or @functions you are not sure about. Read-only, no side effects. "
                + "Calling it again in the same session returns only an already-loaded notice; reuse the earlier catalog.";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", Collections.emptyMap());
        parameters.put("required", List.of());
        parameters.put("additionalProperties", false);
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            // 纯文本目录：llmData 是 String 时序列化器原样返回，保留换行，模型读起来和提示词一致。
            String catalog = OpenUiResources.componentsCatalog();
            if (context == null) {
                return fullPayload(catalog);
            }
            String version = OpenUiCatalogLoadStateStore.versionOf(catalog);
            loadStateStore.hydrate(context);
            if (version.equals(context.getLoadedOpenUiCatalogVersion())) {
                return stubPayload(catalog);
            }
            context.setLoadedOpenUiCatalogVersion(version);
            loadStateStore.persist(context, version);
            return fullPayload(catalog);
        } catch (IllegalStateException e) {
            log.warn("get_ui_components 无法读取组件目录", e);
            return ToolResultPayload.failureFrom(e.getMessage(), null);
        }
    }

    private ToolResultPayload fullPayload(String catalog) {
        return ToolResultPayload.builder()
                .toolResult(catalog)
                .llmData(catalog)
                .llmObservation(catalog)
                .failed(Boolean.FALSE)
                .build();
    }

    private ToolResultPayload stubPayload(String catalog) {
        return ToolResultPayload.builder()
                // 去重时返回值本身就是提示：落库、下发前端、喂给模型消费同一份数据。
                .toolResult(ALREADY_LOADED_OBSERVATION)
                .llmData(catalog)
                .llmObservation(ALREADY_LOADED_OBSERVATION)
                .failed(Boolean.FALSE)
                .build();
    }
}
