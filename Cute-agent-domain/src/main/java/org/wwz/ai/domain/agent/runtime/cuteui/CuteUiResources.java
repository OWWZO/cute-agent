package org.wwz.ai.domain.agent.runtime.cuteui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * JS 界面修复提示词资源。
 */
public final class CuteUiResources {

    private static final String REPAIR_SYSTEM_PROMPT = "cuteui/repair-system.txt";
    private static final String RESIDENT_PROMPT = "cuteui/prompt-resident.txt";
    private static final String COMPONENTS_INDEX = "cuteui/components-index.txt";
    private static final String COMPONENTS_CATALOG = "cuteui/components-extended.txt";
    private static final String SYSTEM_PROMPT_TEXT = load(REPAIR_SYSTEM_PROMPT);
    private static final String RESIDENT_PROMPT_TEXT = load(RESIDENT_PROMPT);
    private static final String COMPONENTS_INDEX_TEXT = load(COMPONENTS_INDEX);
    private static final String COMPONENTS_CATALOG_TEXT = load(COMPONENTS_CATALOG);

    private CuteUiResources() {
    }

    public static String repairSystemPrompt() {
        return SYSTEM_PROMPT_TEXT;
    }

    public static String residentPrompt() {
        return RESIDENT_PROMPT_TEXT;
    }

    public static String componentsIndex() {
        return COMPONENTS_INDEX_TEXT;
    }

    public static String componentsCatalog() {
        return COMPONENTS_CATALOG_TEXT;
    }

    private static String load(String path) {
        try (InputStream stream = CuteUiResources.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("缺少 cute-ui 资源: " + path);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取 cute-ui 资源失败: " + path, e);
        }
    }
}
