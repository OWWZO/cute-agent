package org.wwz.ai.application.hotspot.support;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 对外展示文本规则：信源展示名去掉编辑备注与 X 句柄，和 AIHOT 的 publicSourceName 保持一致。
 */
public final class HotspotPublicText {

    private static final Pattern BRACKET_NOTE = Pattern.compile("（[^（）]*）");
    private static final Pattern X_PREFIX = Pattern.compile("^X[:：]\\s*(.*?)\\s*(?:\\(@[^)]*\\))?\\s*$");
    private static final Pattern HANDLE = Pattern.compile("@\\w+");

    private HotspotPublicText() {
    }

    public static String publicSourceName(String name) {
        if (name == null) {
            return "";
        }
        String bare = name;
        while (BRACKET_NOTE.matcher(bare).find()) {
            bare = BRACKET_NOTE.matcher(bare).replaceAll(" ");
        }
        Matcher x = X_PREFIX.matcher(bare);
        String value = x.find() ? x.group(1) : bare;
        String cleaned = value.replaceAll("\\s+", " ").trim();
        if (!cleaned.isEmpty()) {
            return cleaned;
        }
        Matcher handle = HANDLE.matcher(name);
        return handle.find() ? handle.group() : name.trim();
    }
}
