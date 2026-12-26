package org.wwz.ai.domain.hotspot.site;

import lombok.Builder;
import lombok.Value;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 公开站点的主题目录：公司、技术方向与内容形态。主题配置来自 hotspot/topics.json。
 */
public final class HotspotTopicCatalog {

    private static final Map<String, String> TAG_DISPLAY = Map.ofEntries(
            Map.entry("论文/研究", "论文"),
            Map.entry("开源/仓库", "开源"),
            Map.entry("教程/实践", "教程"),
            Map.entry("现象/趋势", "趋势"),
            Map.entry("评测/基准", "评测"),
            Map.entry("安全/对齐", "安全"),
            Map.entry("政策/监管", "政策"),
            Map.entry("数据/训练", "数据与训练"),
            Map.entry("部署/工程", "工程部署"),
            Map.entry("MCP/工具调用", "MCP 与工具调用"),
            Map.entry("非AI/通用工具", ""));

    private static final Map<String, String> ENTITY_DISPLAY_TAGS = Map.ofEntries(
            Map.entry("openai", "OpenAI"),
            Map.entry("anthropic", "Anthropic"),
            Map.entry("google", "Google"),
            Map.entry("deepseek", "DeepSeek"),
            Map.entry("xai", "xAI"),
            Map.entry("meta", "Meta"),
            Map.entry("microsoft", "Microsoft"),
            Map.entry("hugging-face", "Hugging Face"));

    private static final Map<String, List<String>> ENTITY_EXTRA_NAMES = Map.ofEntries(
            Map.entry("openai", List.of("OpenAI", "ChatGPT", "GPT", "Sora", "Codex")),
            Map.entry("anthropic", List.of("Anthropic", "Claude", "Claude Code")),
            Map.entry("google", List.of("Google", "Gemini", "DeepMind", "Veo", "Gemma")),
            Map.entry("deepseek", List.of("DeepSeek", "深度求索")),
            Map.entry("qwen", List.of("Qwen", "通义", "千问", "阿里")),
            Map.entry("kimi", List.of("Kimi", "月之暗面", "Moonshot")),
            Map.entry("minimax", List.of("MiniMax", "海螺")),
            Map.entry("zhipu", List.of("智谱", "GLM", "Z.ai")),
            Map.entry("xai", List.of("xAI", "Grok")),
            Map.entry("meta", List.of("Meta", "Llama")),
            Map.entry("microsoft", List.of("Microsoft", "微软", "Copilot")),
            Map.entry("nvidia", List.of("NVIDIA", "英伟达")),
            Map.entry("hugging-face", List.of("Hugging Face", "HuggingFace")),
            Map.entry("cursor", List.of("Cursor", "Anysphere")),
            Map.entry("openrouter", List.of("OpenRouter")),
            Map.entry("bytedance", List.of("字节跳动", "豆包", "ByteDance", "Doubao")),
            Map.entry("tencent", List.of("腾讯", "混元", "Tencent", "Hunyuan")),
            Map.entry("baidu", List.of("百度", "文心", "Baidu", "ERNIE")),
            Map.entry("ant-group", List.of("蚂蚁", "百灵", "Ant Group", "Ant Ling")),
            Map.entry("stepfun", List.of("阶跃星辰", "StepFun")),
            Map.entry("openbmb", List.of("面壁智能", "OpenBMB", "MiniCPM")),
            Map.entry("xiaomi", List.of("小米", "Xiaomi", "MiMo")),
            Map.entry("kling", List.of("可灵", "Kling", "快手", "Kuaishou")),
            Map.entry("meituan", List.of("美团", "Meituan", "LongCat")),
            Map.entry("sensetime", List.of("商汤", "SenseTime")),
            Map.entry("mistral", List.of("Mistral")),
            Map.entry("cohere", List.of("Cohere")),
            Map.entry("perplexity", List.of("Perplexity")),
            Map.entry("unitree", List.of("宇树", "Unitree")),
            Map.entry("manus", List.of("Manus")));

    private static final Map<String, List<String>> ENTITY_ORG_NAMES = Map.ofEntries(
            Map.entry("thinking-machines", List.of("Thinking Machines Lab", "Thinking Machines")),
            Map.entry("openai", List.of("OpenAI")),
            Map.entry("anthropic", List.of("Anthropic")),
            Map.entry("google", List.of("Google DeepMind", "Google Research", "Google", "DeepMind", "谷歌")),
            Map.entry("deepseek", List.of("DeepSeek", "深度求索")),
            Map.entry("qwen", List.of("通义千问", "通义实验室", "阿里巴巴", "阿里云", "阿里",
                    "Qwen Team", "Qwen", "Alibaba")),
            Map.entry("kimi", List.of("Moonshot AI", "月之暗面", "Kimi")),
            Map.entry("minimax", List.of("MiniMax", "稀宇科技")),
            Map.entry("zhipu", List.of("智谱AI", "智谱", "Zhipu AI", "Z.ai")),
            Map.entry("xai", List.of("SpaceX Super Intelligence", "SpaceXAI", "SpaceXSI", "xAI")),
            Map.entry("meta", List.of("Meta Superintelligence Labs", "Meta AI", "Meta")),
            Map.entry("microsoft", List.of("Microsoft Research", "Microsoft AI", "Microsoft", "微软")),
            Map.entry("nvidia", List.of("NVIDIA", "英伟达")),
            Map.entry("hugging-face", List.of("Hugging Face", "HuggingFace")),
            Map.entry("cursor", List.of("Cursor")),
            Map.entry("openrouter", List.of("OpenRouter")),
            Map.entry("ant-group", List.of("蚂蚁集团", "蚂蚁百灵", "Ant Group", "Ant Ling", "inclusionAI")),
            Map.entry("tencent", List.of("腾讯", "腾讯混元", "腾讯混元团队", "Tencent",
                    "Tencent Hunyuan", "Tencent-Hunyuan")),
            Map.entry("bytedance", List.of("字节跳动", "ByteDance", "ByteDance Seed", "字节 Seed")),
            Map.entry("baidu", List.of("百度", "百度集团", "Baidu", "Baidu Inc.")),
            Map.entry("stepfun", List.of("阶跃星辰", "StepFun")),
            Map.entry("openbmb", List.of("面壁智能", "OpenBMB", "北京面壁智能科技股份有限公司")),
            Map.entry("xiaomi", List.of("小米", "Xiaomi", "Xiaomi MiMo", "小米 MiMo")),
            Map.entry("kling", List.of("可灵AI", "可灵", "Kling AI", "Kling", "快手", "Kuaishou")),
            Map.entry("meituan", List.of("美团", "Meituan", "Meituan LongCat", "美团 LongCat")),
            Map.entry("sensetime", List.of("商汤科技", "商汤", "SenseTime")),
            Map.entry("shengshu", List.of("生数科技", "Shengshu")),
            Map.entry("kunlun", List.of("昆仑万维", "Kunlun", "天工")),
            Map.entry("xiaohongshu", List.of("小红书", "小红书技术团队", "REDtech")),
            Map.entry("jingdong", List.of("京东", "京东科技", "JD.com", "JoyAI")),
            Map.entry("mistral", List.of("Mistral AI", "Mistral")),
            Map.entry("cohere", List.of("Cohere", "Cohere Labs")),
            Map.entry("perplexity", List.of("Perplexity", "Perplexity AI")),
            Map.entry("elevenlabs", List.of("ElevenLabs")),
            Map.entry("suno", List.of("Suno", "Suno AI")),
            Map.entry("midjourney", List.of("Midjourney")),
            Map.entry("cognition", List.of("Cognition", "Cognition AI", "Cognition Labs")),
            Map.entry("luma-ai", List.of("Luma AI", "Luma Labs")),
            Map.entry("pixverse", List.of("PixVerse")),
            Map.entry("manus", List.of("Manus", "Manus AI")),
            Map.entry("figure-ai", List.of("Figure AI")),
            Map.entry("physical-intelligence", List.of("Physical Intelligence")),
            Map.entry("unitree", List.of("宇树科技", "宇树", "Unitree", "Unitree Robotics")),
            Map.entry("safe-superintelligence", List.of("Safe Superintelligence")),
            Map.entry("waymo", List.of("Waymo")),
            Map.entry("amazon", List.of("Amazon", "AWS", "Amazon Web Services", "亚马逊")),
            Map.entry("apple", List.of("Apple", "苹果")));

    private final List<Group> groups;
    private final List<Topic> topics;
    private final Map<String, Topic> bySlug;
    private final Map<String, String> tagTopic;
    private final Map<Topic, Pattern> patterns;

    public HotspotTopicCatalog(List<Group> groups, List<Topic> topics) {
        this.groups = List.copyOf(groups);
        List<Topic> resolved = new ArrayList<>();
        Map<String, Topic> index = new LinkedHashMap<>();
        Map<String, String> tagIndex = new LinkedHashMap<>();
        Map<Topic, Pattern> patternIndex = new LinkedHashMap<>();
        for (Topic raw : topics) {
            Topic topic = resolve(raw);
            resolved.add(topic);
            index.put(topic.getSlug(), topic);
            for (String tag : topic.getTags()) {
                if (topic.getEntityId() == null) {
                    tagIndex.putIfAbsent(tag, topic.getSlug());
                }
            }
            if (topic.getEntityId() != null) {
                String display = ENTITY_DISPLAY_TAGS.get(topic.getEntityId());
                if (display != null) {
                    tagIndex.putIfAbsent(display, topic.getSlug());
                }
            }
            if (!topic.getNames().isEmpty()) {
                patternIndex.put(topic, Pattern.compile(titlePattern(topic.getNames()), Pattern.CASE_INSENSITIVE));
            }
        }
        this.topics = List.copyOf(resolved);
        this.bySlug = Collections.unmodifiableMap(index);
        this.tagTopic = Collections.unmodifiableMap(tagIndex);
        this.patterns = Collections.unmodifiableMap(patternIndex);
    }

    public static HotspotTopicCatalog empty() {
        return new HotspotTopicCatalog(List.of(), List.of());
    }

    public List<Group> getGroups() {
        return groups;
    }

    public List<Topic> getTopics() {
        return topics;
    }

    public Optional<Topic> find(String slug) {
        return slug == null ? Optional.empty() : Optional.ofNullable(bySlug.get(slug));
    }

    public Optional<Group> group(String key) {
        return groups.stream().filter(group -> group.getKey().equals(key)).findFirst();
    }

    public List<Topic> match(String title, String originalTitle, List<String> tags) {
        List<String> safeTags = tags == null ? List.of() : tags;
        long entityCount = safeTags.stream().filter(tag -> tag.startsWith("entity:")).count();
        List<Topic> matched = new ArrayList<>();
        for (Topic topic : topics) {
            if (topic.getTags().stream().noneMatch(safeTags::contains)) {
                continue;
            }
            if (topic.getEntityId() != null && entityCount > 1) {
                Pattern pattern = patterns.get(topic);
                if (pattern != null && !pattern.matcher(nullToEmpty(title)).find()
                        && !pattern.matcher(nullToEmpty(originalTitle)).find()) {
                    continue;
                }
            }
            matched.add(topic);
        }
        return matched;
    }

    public List<String> matchSlugs(String title, String originalTitle, List<String> tags) {
        return match(title, originalTitle, tags).stream().map(Topic::getSlug).toList();
    }

    public List<String> matchSlugs(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> slugs = new ArrayList<>();
        for (Topic topic : topics) {
            Pattern pattern = patterns.get(topic);
            if (pattern != null && pattern.matcher(text).find()) {
                slugs.add(topic.getSlug());
            }
        }
        return slugs;
    }

    public Map<String, String> tagTopics(List<String> tags) {
        Map<String, String> out = new LinkedHashMap<>();
        if (tags == null) {
            return out;
        }
        for (String tag : tags) {
            String slug = tagTopic.get(tag);
            if (slug != null) {
                out.put(tag, slug);
            }
        }
        return out;
    }

    public List<TopicLink> links(List<String> slugs) {
        if (slugs == null) {
            return List.of();
        }
        List<TopicLink> out = new ArrayList<>();
        for (String slug : slugs) {
            Topic topic = bySlug.get(slug);
            if (topic != null) {
                out.add(new TopicLink(topic.getSlug(), topic.getName()));
            }
        }
        return out;
    }

    public Optional<String> entityTagForQuery(String query) {
        if (query == null || query.isBlank()) {
            return Optional.empty();
        }
        String normalized = query.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        for (Topic topic : topics) {
            if (topic.getEntityId() == null) {
                continue;
            }
            for (String name : topic.getNames()) {
                if (name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT).equals(normalized)) {
                    return Optional.of("entity:" + topic.getEntityId());
                }
            }
        }
        return Optional.empty();
    }

    public static String displayTag(String tag) {
        if (tag == null) {
            return null;
        }
        if (TAG_DISPLAY.containsKey(tag)) {
            String shown = TAG_DISPLAY.get(tag);
            return shown == null || shown.isBlank() ? null : shown;
        }
        return tag.startsWith("entity:") ? null : tag;
    }

    public static List<String> displayTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String tag : tags) {
            String shown = displayTag(tag);
            if (shown != null) {
                out.add(shown);
            }
        }
        return out;
    }

    private static Topic resolve(Topic raw) {
        Set<String> tags = new LinkedHashSet<>();
        Set<String> names = new LinkedHashSet<>();
        if (raw.getEntityId() != null) {
            tags.add("entity:" + raw.getEntityId());
            addName(names, raw.getName());
            for (String alias : raw.getAliases()) {
                addName(names, alias);
            }
            for (String extra : ENTITY_EXTRA_NAMES.getOrDefault(raw.getEntityId(), List.of())) {
                addName(names, extra);
            }
        } else {
            tags.addAll(raw.getTags());
        }
        return Topic.builder()
                .slug(raw.getSlug())
                .name(raw.getName())
                .group(raw.getGroup())
                .definition(raw.getDefinition())
                .entityId(raw.getEntityId())
                .aliases(List.copyOf(raw.getAliases()))
                .tags(List.copyOf(tags))
                .names(List.copyOf(names))
                .orgNames(raw.getEntityId() == null ? List.of()
                        : ENTITY_ORG_NAMES.getOrDefault(raw.getEntityId(), List.of()))
                .build();
    }

    private static void addName(Set<String> names, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String trimmed = raw.trim();
        names.add(trimmed);
        for (String part : trimmed.split("/")) {
            String value = part.trim();
            if (!value.isEmpty()) {
                names.add(value);
            }
        }
    }

    private static String titlePattern(List<String> rawNames) {
        List<String> names = new ArrayList<>(rawNames);
        names.sort((left, right) -> Integer.compare(right.length(), left.length()));
        List<String> quoted = names.stream().map(Pattern::quote).toList();
        return "(?<![A-Za-z])(" + String.join("|", quoted) + ")(?![A-Za-z])";
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    @Value
    @Builder
    public static class Group {
        String key;
        String name;
        String blurb;
    }

    @Value
    @Builder
    public static class Topic {
        String slug;
        String name;
        String group;
        String definition;
        String entityId;
        @Builder.Default
        List<String> aliases = List.of();
        @Builder.Default
        List<String> tags = List.of();
        @Builder.Default
        List<String> names = List.of();
        @Builder.Default
        List<String> orgNames = List.of();
    }

    public record TopicLink(String slug, String name) {
    }
}
