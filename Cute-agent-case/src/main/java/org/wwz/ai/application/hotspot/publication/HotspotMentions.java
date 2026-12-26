package org.wwz.ai.application.hotspot.publication;

import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.MentionTarget;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog.Topic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 公开文本中的主题提及：对齐 AIHOT 的词典、边界判断、共享名占位与首次提及顺序。
 */
public final class HotspotMentions {

    private static final List<Builtin> BUILTINS = List.of(
            new Builtin("agent", List.of("AI Agent", "Agent", "AI 智能体", "智能体")),
            new Builtin("mcp", List.of("Model Context Protocol", "MCP")),
            new Builtin("coding", List.of("Vibe Coding", "AI Coding", "AI 编程", "AI 编码")),
            new Builtin("rag", List.of("RAG", "检索增强生成")));

    private final List<Name> names;

    public HotspotMentions(HotspotTopicCatalog catalog) {
        this.names = namesOf(withoutSharedNames(targets(catalog)));
    }

    public List<MentionTarget> mentionsIn(String... texts) {
        return mentionsIn(Arrays.asList(texts));
    }

    public List<MentionTarget> mentionsIn(List<String> texts) {
        Map<String, Set<String>> found = new LinkedHashMap<>();
        for (String text : texts) {
            if (text == null || text.isEmpty()) {
                continue;
            }
            for (Span span : spans(text)) {
                found.computeIfAbsent(span.name().href(), ignored -> new LinkedHashSet<>())
                        .add(span.name().text());
            }
        }
        List<MentionTarget> out = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : found.entrySet()) {
            out.add(new MentionTarget(entry.getKey(), List.copyOf(entry.getValue())));
        }
        return List.copyOf(out);
    }

    private static List<MentionTarget> targets(HotspotTopicCatalog catalog) {
        List<MentionTarget> out = new ArrayList<>();
        if (catalog == null) {
            return out;
        }
        for (Topic topic : catalog.getTopics()) {
            if (!"company".equals(topic.getGroup())) {
                continue;
            }
            Set<String> names = new LinkedHashSet<>();
            addName(names, topic.getName());
            for (String part : nameParts(topic.getName())) {
                addName(names, part);
            }
            for (String alias : topic.getAliases()) {
                addName(names, alias);
            }
            for (String orgName : topic.getOrgNames()) {
                addName(names, orgName);
            }
            names.remove(topic.getSlug());
            out.add(new MentionTarget("/topics/" + topic.getSlug(), List.copyOf(names)));
        }
        for (Builtin builtin : BUILTINS) {
            if (catalog.find(builtin.slug()).isPresent()) {
                out.add(new MentionTarget("/topics/" + builtin.slug(), builtin.names()));
            }
        }
        return out;
    }

    private static List<String> nameParts(String name) {
        if (name == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : name.split("/")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static void addName(Set<String> names, String name) {
        if (name != null && !name.isBlank()) {
            names.add(name.trim());
        }
    }

    private static List<MentionTarget> withoutSharedNames(List<MentionTarget> targets) {
        Map<String, Set<String>> owners = new LinkedHashMap<>();
        for (MentionTarget target : targets) {
            for (String name : target.names()) {
                owners.computeIfAbsent(skeleton(name).text(), ignored -> new LinkedHashSet<>())
                        .add(target.href());
            }
        }
        List<String> shared = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (MentionTarget target : targets) {
            for (String name : target.names()) {
                if (owners.get(skeleton(name).text()).size() > 1 && seen.add(name)) {
                    shared.add(name);
                }
            }
        }
        List<MentionTarget> out = new ArrayList<>();
        for (MentionTarget target : targets) {
            Set<String> unique = new LinkedHashSet<>();
            Set<String> kept = new LinkedHashSet<>();
            for (String name : target.names()) {
                if (unique.add(name) && owners.get(skeleton(name).text()).size() == 1) {
                    kept.add(name);
                }
            }
            if (!kept.isEmpty()) {
                out.add(new MentionTarget(target.href(), List.copyOf(kept)));
            }
        }
        if (!shared.isEmpty()) {
            out.add(new MentionTarget(null, List.copyOf(shared)));
        }
        return out;
    }

    private static List<Name> namesOf(List<MentionTarget> targets) {
        List<Name> out = new ArrayList<>();
        for (MentionTarget target : targets) {
            for (String text : target.names()) {
                String key = skeleton(text).text();
                if (key.isEmpty()) {
                    continue;
                }
                String exact = hasDigit(text) ? null : stripped(text);
                out.add(new Name(text, key, exact, target.href()));
            }
        }
        out.sort((left, right) -> Integer.compare(right.key().length(), left.key().length()));
        return List.copyOf(out);
    }

    private List<Span> spans(String text) {
        Skeleton skeleton = skeleton(text);
        List<Span> found = new ArrayList<>();
        for (Name name : names) {
            for (int index = skeleton.text().indexOf(name.key()); index >= 0;
                 index = skeleton.text().indexOf(name.key(), index + 1)) {
                int start = skeleton.at()[index];
                int end = skeleton.at()[index + name.key().length() - 1] + 1;
                boolean held = name.href() == null || !bounded(text, start, end)
                        || (name.exact() != null
                        && !stripped(text.substring(start, end)).equals(name.exact()));
                found.add(new Span(start, end, name, held));
            }
        }
        found.sort((left, right) -> left.start() != right.start()
                ? Integer.compare(left.start(), right.start())
                : Integer.compare(right.end(), left.end()));
        List<Span> kept = new ArrayList<>();
        int reach = 0;
        for (Span span : found) {
            if (span.start() < reach) {
                continue;
            }
            kept.add(span);
            reach = span.end();
        }
        return kept;
    }

    private static boolean bounded(String text, int start, int end) {
        if (isWord(text, start)
                && (isWord(text, start - 1) || joined(text, start - 1, start - 2))) {
            return false;
        }
        if (isWord(text, end - 1) && joined(text, end, end + 1)) {
            return false;
        }
        int next = end;
        while (next < text.length()
                && (text.charAt(next) == ' ' || text.charAt(next) == '\u00a0')) {
            next++;
        }
        return !isWord(text, next);
    }

    private static boolean isWord(String text, int index) {
        if (index < 0 || index >= text.length()) {
            return false;
        }
        char value = text.charAt(index);
        return (value >= 'A' && value <= 'Z')
                || (value >= 'a' && value <= 'z')
                || (value >= '0' && value <= '9');
    }

    private static boolean joined(String text, int index, int next) {
        if (index < 0 || index >= text.length()) {
            return false;
        }
        char value = text.charAt(index);
        return (value == '-' || value == '_' || value == '.' || value == '/')
                && isWord(text, next);
    }

    private static Skeleton skeleton(String text) {
        StringBuilder out = new StringBuilder();
        int[] at = new int[text.length()];
        int count = 0;
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index);
            if (isSeparator(value)) {
                continue;
            }
            String lower = String.valueOf(value).toLowerCase(Locale.ROOT);
            out.append(lower.length() == 1 ? lower.charAt(0) : value);
            at[count++] = index;
        }
        return new Skeleton(out.toString(), Arrays.copyOf(at, count));
    }

    private static String stripped(String text) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index);
            if (!isSeparator(value)) {
                out.append(value);
            }
        }
        return out.toString();
    }

    private static boolean hasDigit(String text) {
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index);
            if (value >= '0' && value <= '9') {
                return true;
            }
        }
        return false;
    }

    private static boolean isSeparator(char value) {
        return value == '_' || value == '-'
                || (value >= '\u2010' && value <= '\u2013')
                || isJsWhitespace(value);
    }

    private static boolean isJsWhitespace(char value) {
        return value == '\t' || value == '\n' || value == '\u000b' || value == '\f'
                || value == '\r' || value == ' ' || value == '\u00a0' || value == '\u1680'
                || (value >= '\u2000' && value <= '\u200a') || value == '\u2028'
                || value == '\u2029' || value == '\u202f' || value == '\u205f'
                || value == '\u3000' || value == '\ufeff';
    }

    private record Builtin(String slug, List<String> names) {
    }

    private record Name(String text, String key, String exact, String href) {
    }

    private record Span(int start, int end, Name name, boolean held) {
    }

    private record Skeleton(String text, int[] at) {
    }
}
