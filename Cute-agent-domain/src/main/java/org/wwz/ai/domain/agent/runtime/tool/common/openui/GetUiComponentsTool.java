package org.wwz.ai.domain.agent.runtime.tool.common.openui;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiResources;
import org.wwz.ai.domain.agent.runtime.prompt.UiProtocolMode;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * cute-ui 扩展组件目录查询工具。
 *
 * <p>常驻提示词里有核心组件的完整契约，扩展组件只列名字、分组和一句用途；
 * 需要 Map、Svg、HtmlView 这类扩展组件时，按 names 一次批量取完整契约
 * （query/category 同样直达完整定义），无参索引只作兜底浏览。只读，无副作用。</p>
 *
 * <p>查询匹配（2026-12-25 修复三类卡片全灭）：模型天然用英文概念词
 * （progress/todo/input…）或中文概念词（进度/待办/输入…）查目录，而目录是
 * 「中文分组 + 英文组件名 + 中文描述」，且核心组件不在扩展目录里——旧实现只做
 * 签名行子串匹配，progress/input/todo 必然查不到并以工具失败收场，模型随后放弃
 * 输出界面块。因此匹配层补齐：核心组件签名并入可查范围、中英概念别名表、
 * 分组名参与 query 匹配、category 中英模糊匹配；真查不到时返回结构化诊断
 * （可用分组 + 建议 query + 全量索引入口 + 用核心组件拼装的指令），
 * 作为正常搜索结果返回而不是工具失败，避免把模型逼进死路。</p>
 */
@Slf4j
public class GetUiComponentsTool implements BaseTool {

    public static final String ALREADY_LOADED_OBSERVATION =
            "本会话已加载过 UI 组件目录，内容未变化，请复用之前的目录。";

    /** 单次查询最多回传的签名行数，防止 query='a' 这类宽泛词把整包目录塞回上下文。 */
    private static final int MAX_MATCHED_LINES = 40;

    private static final String CORE_GROUP_CUTEUI = "核心组件（已在系统提示词里）";

    /**
     * 中英概念词 → 组件名别名表。目标名在当前协议目录（扩展 + 核心）里不存在时
     * 自动忽略，所以同一张表可同时服务 cute-ui 与 openui 两套目录
     * （如 Textarea 只在 cute-ui 核心、TextArea 只在 openui 扩展）。
     * 键为归一化形式：小写、去空格/连字符/下划线。
     */
    private static final Map<String, List<String>> CONCEPT_ALIASES = buildConceptAliases();

    /** category 英文/中文概念词 → 分组名关键词（任一命中即整组返回）。 */
    private static final Map<String, List<String>> CATEGORY_GROUP_KEYWORDS = Map.ofEntries(
            Map.entry("form", List.of("表单", "Forms")),
            Map.entry("forms", List.of("表单", "Forms")),
            Map.entry("表单", List.of("表单", "Forms")),
            Map.entry("chart", List.of("图表", "Charts")),
            Map.entry("charts", List.of("图表", "Charts")),
            Map.entry("图表", List.of("图表", "Charts")),
            Map.entry("table", List.of("Tables", "数据展示")),
            Map.entry("tables", List.of("Tables", "数据展示")),
            Map.entry("表格", List.of("Tables", "数据展示")),
            Map.entry("list", List.of("列表", "Data Display")),
            Map.entry("card", List.of("卡片", "Cards")),
            Map.entry("cards", List.of("卡片", "Cards")),
            Map.entry("layout", List.of("布局", "Layout")),
            Map.entry("布局", List.of("布局", "Layout")),
            Map.entry("content", List.of("内容", "Content")),
            Map.entry("内容", List.of("内容", "Content")),
            Map.entry("host", List.of("宿主", "Extended")),
            Map.entry("core", List.of("核心", "Core")),
            Map.entry("核心", List.of("核心", "Core")));

    private static Map<String, List<String>> buildConceptAliases() {
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        putAlias(aliases, List.of("Progress", "Steps", "Slider", "MetricCard", "Chart"),
                "progress", "progressbar", "进度", "进度条", "完成度");
        // 待办/清单类：复选框 + 列表拼。
        putAlias(aliases, List.of("Checkbox", "CheckBoxGroup", "List"),
                "todo", "todos", "checklist", "tasklist", "tasks", "待办", "清单", "任务列表", "待办清单");
        putAlias(aliases, List.of("Table", "EditableTable", "EntityList"),
                "table", "datatable", "grid", "表格", "数据表", "数据表格");
        putAlias(aliases, List.of("Form", "FormControl", "Input", "Textarea", "TextArea", "Select", "Button", "Buttons"),
                "form", "表单", "填写", "录入");
        putAlias(aliases, List.of("Chart", "BarChart", "LineChart", "PieChart", "AreaChart", "HorizontalBarChart", "RadialChart", "SingleStackedBarChart", "ScatterChart", "RadarChart", "Sparkline", "MiniBarChart", "MiniLineChart", "MiniAreaChart", "HeatmapChart", "FunnelChart", "CalendarHeatmap", "LiveChart"),
                "chart", "graph", "图表", "柱状图", "折线图", "饼图");
        putAlias(aliases, List.of("List", "EntityList"),
                "list", "列表");
        putAlias(aliases, List.of("Button", "Buttons", "IconButton"),
                "button", "buttons", "按钮");
        putAlias(aliases, List.of("Input", "Textarea", "TextArea", "FormControl"),
                "input", "textfield", "textbox", "输入", "输入框", "文本框");
        putAlias(aliases, List.of("Card", "MetricCard"),
                "card", "卡片");
        putAlias(aliases, List.of("Checkbox", "CheckBoxGroup"),
                "checkbox", "check", "复选框", "勾选", "多选");
        putAlias(aliases, List.of("RadioGroup", "SegmentedControl", "OptionCards", "CheckBoxGroup"),
                "radio", "单选");
        putAlias(aliases, List.of("Select", "SegmentedControl", "Chips", "RadioGroup", "CheckBoxGroup"),
                "select", "dropdown", "下拉", "下拉框", "选择器");
        putAlias(aliases, List.of("Slider"),
                "slider", "range", "滑杆", "滑动条");
        putAlias(aliases, List.of("Switch", "SwitchGroup", "CheckBoxGroup"),
                "switch", "toggle", "开关");
        putAlias(aliases, List.of("DatePicker", "CalendarHeatmap"),
                "date", "datepicker", "calendar", "日期", "日历", "日期选择");
        putAlias(aliases, List.of("Tabs"),
                "tab", "tabs", "标签页", "选项卡");
        putAlias(aliases, List.of("Modal", "Popover"),
                "modal", "dialog", "popup", "弹窗", "对话框");
        putAlias(aliases, List.of("Steps", "Wizard"),
                "step", "steps", "stepper", "wizard", "向导", "步骤", "步骤条");
        putAlias(aliases, List.of("Tag", "Badge", "TagBlock"),
                "tag", "badge", "标签", "徽标");
        putAlias(aliases, List.of("RadioGroup", "CheckBoxGroup"),
                "chips", "chip", "标签式单选", "标签式多选");
        putAlias(aliases, List.of("Image", "ImageBlock", "ImageGallery", "SearchImage"),
                "image", "picture", "photo", "图片", "图像");
        putAlias(aliases, List.of("Map", "MapMarker"),
                "map", "地图");
        putAlias(aliases, List.of("Timer"),
                "timer", "countdown", "计时", "倒计时", "计时器");
        putAlias(aliases, List.of("Text", "TextContent", "Heading", "Title"),
                "text", "文本", "文字");
        putAlias(aliases, List.of("Heading", "Title", "CardHeader", "InlineHeader"),
                "heading", "title", "标题");
        putAlias(aliases, List.of("MetricCard", "BoldText"),
                "metric", "kpi", "指标", "指标卡", "数据卡");
        putAlias(aliases, List.of("Stack", "Row", "Grid", "Box", "Col", "Buttons"),
                "layout", "布局", "排版");
        putAlias(aliases, List.of("OptionCards", "RadioGroup", "Flashcard"),
                "quiz", "question", "问答", "测验", "题目");
        putAlias(aliases, List.of("Slider", "Input", "MetricCard", "Text"),
                "calculator", "计算器", "计算");
        putAlias(aliases, List.of("MetricCard", "Chart", "Card", "Grid"),
                "dashboard", "看板", "仪表盘", "数据看板");
        putAlias(aliases, List.of("ImageGallery", "Carousel"),
                "gallery", "画廊", "图库");
        putAlias(aliases, List.of("Carousel"),
                "carousel", "轮播");
        putAlias(aliases, List.of("Accordion"),
                "accordion", "collapse", "折叠", "折叠面板");
        putAlias(aliases, List.of("Input", "SearchImage"),
                "search", "搜索", "查找");
        putAlias(aliases, List.of("Alert", "Callout", "TextCallout"),
                "alert", "notice", "提示", "提示条", "警告", "横幅");
        putAlias(aliases, List.of("Avatar", "ImageText"),
                "avatar", "头像");
        putAlias(aliases, List.of("EmptyState"),
                "empty", "emptystate", "空状态", "无数据", "暂无数据");
        putAlias(aliases, List.of("Code", "CodeBlock"),
                "code", "代码");
        putAlias(aliases, List.of("Separator", "Divider"),
                "separator", "divider", "分隔线", "分割线");
        putAlias(aliases, List.of("Chart"),
                "BarChart", "LineChart", "AreaChart", "HorizontalBarChart",
                "RadialChart", "PieChart", "SingleStackedBarChart", "ScatterChart");
        putAlias(aliases, List.of("Sparkline"),
                "MiniBarChart", "MiniLineChart", "MiniAreaChart");
        putAlias(aliases, List.of("Steps"), "Wizard");
        putAlias(aliases, List.of("RadioGroup", "CheckBoxGroup"), "Chips", "OptionCards");
        putAlias(aliases, List.of("CheckBoxGroup"), "SwitchGroup");
        putAlias(aliases, List.of("Button"), "IconButton");
        putAlias(aliases, List.of("Box"), "Buttons", "Col");
        putAlias(aliases, List.of("SearchImage"), "Image", "ImageBlock");
        putAlias(aliases, List.of("Heading"), "Title", "CardHeader", "InlineHeader");
        putAlias(aliases, List.of("Text"), "Caption", "Label", "TextContent", "BoldText");
        putAlias(aliases, List.of("RadioGroup"), "SegmentedControl");
        putAlias(aliases, List.of("Badge"), "TagBlock");
        putAlias(aliases, List.of("Table"), "EntityList");
        putAlias(aliases, List.of("List"), "ListItem", "ListBlock");
        putAlias(aliases, List.of("Callout"), "Quote");
        putAlias(aliases, List.of("ImageText"), "IconText");
        putAlias(aliases, List.of("MetricCard"),
                "MetricIndicator", "MetricIndicatorInline", "MetricIndicatorWithStrikethrough");
        return Map.copyOf(aliases);
    }

    private static void putAlias(Map<String, List<String>> aliases, List<String> targets, String... keys) {
        for (String key : keys) {
            aliases.put(normalize(key), targets);
        }
    }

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
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true);
    }

    @Override
    public String getDescription() {
        return "Get full contracts (params, events, children) for the interactive UI components "
                + "beyond the core set in your system prompt. Their names, groups and purposes are "
                + "already listed in your system prompt: pick the ones you need and call ONCE with "
                + "{ names: [...] } batching every component for the block. { query: \"...\" } and "
                + "{ category: \"<group>\" } also return full definitions directly. Call with no "
                + "arguments only as a fallback to browse the index. "
                + "Read-only, no side effects. Repeated no-argument calls return only an already-loaded notice.";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", Map.of(
                "type", "string",
                "description", "Name or keyword; returns matching full definitions."));
        properties.put("category", Map.of(
                "type", "string",
                "description", "Group name from the index, e.g. Charts."));
        properties.put("names", Map.of(
                "type", "array",
                "items", Map.of("type", "string"),
                "description", "Exact component or @function names to return."));

        Map<String, Object> parameters = new HashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of());
        parameters.put("additionalProperties", false);
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        Map<String, Object> params = input instanceof Map<?, ?> map ? toStringMap(map) : Map.of();
        String query = text(params.get("query"));
        String category = text(params.get("category"));
        List<String> names = stringList(params.get("names"));
        UiProtocolMode mode = protocolMode(context);
        try {
            if (query == null && category == null && names.isEmpty()) {
                return indexPayload(context, mode);
            }
            List<Entry> entries = entries(mode);
            // 会话内缓存：names-only 重复查询只返回还没加载过的增量；
            // 全部已加载时只回提示，避免同轮反复整包目录塞上下文。
            List<String> effectiveNames = names;
            if (context != null && query == null && category == null && !names.isEmpty()) {
                effectiveNames = names.stream()
                        .filter(name -> !context.isUiComponentLoaded(name))
                        .toList();
                if (effectiveNames.isEmpty()) {
                    return fullPayload(ALREADY_LOADED_OBSERVATION
                            + "已加载组件：" + String.join(", ", names) + "。直接按之前的签名写，不要重复查询。");
                }
            }
            String subset = select(entries, query, category, effectiveNames);
            if (subset.isBlank()) {
                // 查不到是正常搜索结果，不是工具失败：给结构化诊断和下一步，
                // 不让模型把「目录没这个词」误读成「界面做不了」。
                return fullPayload(noMatchDiagnostic(entries, query, category, names));
            }
            if (mode == UiProtocolMode.CUTEUI && !effectiveNames.isEmpty()) {
                List<String> missing = effectiveNames.stream()
                        .filter(name -> entries.stream().noneMatch(entry ->
                                entry.name().equalsIgnoreCase(name)
                                        || aliasTargetsFor(name).stream()
                                        .anyMatch(target -> target.equalsIgnoreCase(entry.name()))))
                        .toList();
                if (!missing.isEmpty()) {
                    subset += "\n未命中：" + String.join(", ", missing)
                            + "。直接用已返回的组件或 Stack、Card、Heading、Text 拼装，无需逐个重查。";
                }
            }
            if (context != null && query == null && category == null && !effectiveNames.isEmpty()) {
                context.markUiComponentsLoaded(effectiveNames);
            }
            return fullPayload(subset);
        } catch (IllegalStateException e) {
            log.warn("get_ui_components 无法读取组件目录", e);
            return ToolResultPayload.failureFrom(e.getMessage(), null);
        }
    }

    private Object indexPayload(AgentContext context, UiProtocolMode mode) {
        // 纯文本索引：llmData 是 String 时序列化器原样返回，保留换行，模型读起来和提示词一致。
        String index = CuteUiResources.componentsIndex();
        if (context == null) {
            return fullPayload(index);
        }
        String version = OpenUiCatalogLoadStateStore.versionOf(index);
        loadStateStore.hydrate(context);
        if (version.equals(context.getLoadedOpenUiCatalogVersion())) {
            return stubPayload(index);
        }
        context.setLoadedOpenUiCatalogVersion(version);
        loadStateStore.persist(context, version);
        return fullPayload(index);
    }

    private static UiProtocolMode protocolMode(AgentContext context) {
        if (context == null) {
            return UiProtocolMode.CUTEUI;
        }
        UiProtocolMode configured = UiProtocolMode.CUTEUI;
        if (context.getRuntimeDependencies() != null) {
            CuteConfig config = context.getRuntimeDependencies().getCuteConfig();
            if (config != null) {
                configured = config.getUiProtocolMode();
            }
        }
        return UiProtocolMode.fromPrompt(context.getResolvedSystemPrompt(), configured);
    }

    /** 一条可查的组件签名：所属段（Components/Functions）、分组、签名行、组件名。 */
    private record Entry(String section, String group, String line, String name, boolean core, int order) {
    }

    /**
     * 可查条目 = 扩展目录 + 常驻提示词里的核心组件签名。
     * 核心组件不在扩展目录里，但模型按 input/button/table 查时要能拿到签名，
     * 否则「查不到」会被误读成「没有这个组件」。
     */
    private static List<Entry> entries(UiProtocolMode mode) {
        String catalog = CuteUiResources.componentsCatalog();
        String resident = CuteUiResources.residentPrompt();
        String coreGroup = CORE_GROUP_CUTEUI;

        List<Entry> entries = new ArrayList<>();
        Set<String> seenNames = new LinkedHashSet<>();
        int order = 0;
        String section = null;
        String group = null;
        for (String rawLine : catalog.split("\n")) {
            String line = rawLine.strip();
            if (line.startsWith("## ")) {
                section = line.substring(3).strip();
                group = null;
                continue;
            }
            if (line.startsWith("### ")) {
                group = line.substring(4).strip();
                continue;
            }
            if (!isEntry(line)) {
                continue;
            }
            String name = entryName(line);
            if (!seenNames.add(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            entries.add(new Entry(section, group == null ? "Components" : group, line, name, false, order++));
        }
        for (String rawLine : resident.split("\n")) {
            String line = rawLine.strip();
            if (!isEntry(line) || line.startsWith("@")) {
                continue;
            }
            String name = entryName(line);
            if (!seenNames.add(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            entries.add(new Entry("Components", coreGroup, line, name, true, order++));
        }
        return entries;
    }

    /**
     * 从条目里筛出匹配项并保留分组标题。匹配顺序不重要、结果按
     * 「核心在前、目录原序」输出，模型先看到能直接拼装的核心组件。
     */
    private static String select(List<Entry> entries, String query, String category, List<String> names) {
        Set<String> aliasTargets = new LinkedHashSet<>();
        aliasTargets.addAll(aliasTargetsFor(query));
        aliasTargets.addAll(aliasTargetsFor(category));
        for (String name : names) {
            aliasTargets.addAll(aliasTargetsFor(name));
        }

        List<Entry> matched = new ArrayList<>();
        for (Entry entry : entries) {
            if (matches(entry, query, category, names, aliasTargets)) {
                matched.add(entry);
            }
        }
        matched.sort(Comparator.comparing(Entry::core).reversed().thenComparingInt(Entry::order));
        boolean truncated = matched.size() > MAX_MATCHED_LINES;
        if (truncated) {
            matched = matched.subList(0, MAX_MATCHED_LINES);
        }

        Map<String, List<String>> byGroup = new LinkedHashMap<>();
        List<String> functions = new ArrayList<>();
        for (Entry entry : matched) {
            if ("Functions".equalsIgnoreCase(entry.section())) {
                functions.add(entry.line());
            } else {
                byGroup.computeIfAbsent(entry.group(), key -> new ArrayList<>()).add(entry.line());
            }
        }

        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, List<String>> groupEntry : byGroup.entrySet()) {
            out.append("### ").append(groupEntry.getKey()).append('\n');
            groupEntry.getValue().forEach(line -> out.append(line).append('\n'));
        }
        if (!functions.isEmpty()) {
            out.append("## Functions\n");
            functions.forEach(line -> out.append(line).append('\n'));
        }
        if (truncated) {
            out.append("（命中过多，只显示前 ").append(MAX_MATCHED_LINES)
                    .append(" 条；请用更具体的 query 或 names 缩小范围。）\n");
        }
        return out.toString().strip();
    }

    private static boolean matches(Entry entry,
                                   String query,
                                   String category,
                                   List<String> names,
                                   Set<String> aliasTargets) {
        if (aliasTargets.stream().anyMatch(target -> target.equalsIgnoreCase(entry.name()))) {
            return true;
        }
        if (names.stream().anyMatch(candidate -> candidate.equalsIgnoreCase(entry.name()))) {
            return true;
        }
        if (category != null && categoryMatchesGroup(category, entry.group())) {
            return true;
        }
        if (query != null) {
            String lowerQuery = query.toLowerCase(Locale.ROOT);
            String lowerName = entry.name().toLowerCase(Locale.ROOT);
            if (lowerName.contains(lowerQuery)) {
                return true;
            }
            // 分组名参与匹配：query=图表/表单与交互/Charts 直接整组命中。
            if (entry.group() != null && entry.group().toLowerCase(Locale.ROOT).contains(lowerQuery)) {
                return true;
            }
            // 签名行（含中文描述）匹配；单字 query 太宽，只认组件名。
            // 英文按词边界匹配，避免 form 误命中 format、list 误命中 *List props。
            if (lowerQuery.length() >= 2 && lineMatches(entry.line(), lowerQuery)) {
                return true;
            }
            // 多词 query（"progress bar" / "data table"）逐词再试一遍组件名。
            for (String token : tokens(query)) {
                if (token.length() >= 3 && lowerName.contains(token)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean lineMatches(String line, String lowerQuery) {
        String lowerLine = line.toLowerCase(Locale.ROOT);
        if (isCjk(lowerQuery)) {
            return lowerLine.contains(lowerQuery);
        }
        int from = 0;
        while (true) {
            int index = lowerLine.indexOf(lowerQuery, from);
            if (index < 0) {
                return false;
            }
            boolean leftOk = index == 0 || !Character.isLetter(lowerLine.charAt(index - 1));
            int end = index + lowerQuery.length();
            boolean rightOk = end >= lowerLine.length() || !Character.isLetter(lowerLine.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            from = index + 1;
        }
    }

    private static boolean categoryMatchesGroup(String category, String group) {
        if (group == null) {
            return false;
        }
        String normalizedCategory = normalize(category);
        String normalizedGroup = normalize(group);
        if (normalizedGroup.equals(normalizedCategory)
                || normalizedGroup.contains(normalizedCategory)
                || normalizedCategory.contains(normalizedGroup)) {
            return true;
        }
        List<String> keywords = CATEGORY_GROUP_KEYWORDS.get(normalizedCategory);
        if (keywords == null) {
            return false;
        }
        return keywords.stream().anyMatch(keyword -> group.contains(keyword));
    }

    /**
     * 概念别名展开：整词、逐词（英文）与中文子串三种形态都试。
     * 英文只认整词相等，避免 table 误命中 tab；中文认子串，
     * 让「待办清单」能命中「待办」。
     */
    private static Set<String> aliasTargetsFor(String raw) {
        Set<String> targets = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return targets;
        }
        String normalized = normalize(raw);
        addAlias(targets, normalized);
        for (String token : tokens(raw)) {
            addAlias(targets, token);
            // 英文复数归一：charts/forms/tables 也要命中单数别名。
            if (token.length() > 3 && token.endsWith("s")) {
                addAlias(targets, token.substring(0, token.length() - 1));
            }
        }
        for (Map.Entry<String, List<String>> alias : CONCEPT_ALIASES.entrySet()) {
            String key = alias.getKey();
            if (isCjk(key) && key.length() >= 2 && normalized.contains(key)) {
                targets.addAll(alias.getValue());
            }
        }
        return targets;
    }

    private static void addAlias(Set<String> targets, String key) {
        List<String> hit = CONCEPT_ALIASES.get(key);
        if (hit != null) {
            targets.addAll(hit);
        }
    }

    /** 查不到时的结构化诊断：分组、建议 query、最近似组件名、全量索引入口与拼装指令。 */
    private static String noMatchDiagnostic(List<Entry> entries,
                                            String query,
                                            String category,
                                            List<String> names) {
        List<String> groups = new ArrayList<>();
        for (Entry entry : entries) {
            if (!groups.contains(entry.group())) {
                groups.add(entry.group());
            }
        }
        StringBuilder out = new StringBuilder();
        out.append("NO_MATCH: No components matched ").append(describeQuery(query, category, names)).append(".\n");
        out.append("Available groups: ").append(String.join(", ", groups)).append(".\n");
        out.append("Suggested queries (English): progress, todo, table, form, chart, sparkline, list, button, input, image, card, checkbox.\n");
        out.append("Suggested queries (中文): 进度, 待办, 表格, 表单, 图表, 迷你图, 列表, 按钮, 输入, 图片, 卡片, 复选框.\n");
        List<String> closest = closestNames(entries, query, names);
        if (!closest.isEmpty()) {
            out.append("Closest component names: ").append(String.join(", ", closest)).append(".\n");
        }
        out.append("Full index: call get_ui_components() with no arguments.\n");
        out.append("Do not invent a component with this name, and do not give up on the interface: "
                + "compose it from the core components already in your system prompt "
                + "(Stack/Card/Text/Heading/Button/Input/Textarea/Select/Slider/Switch/Checkbox/Table/MetricCard) "
                + "or query one of the suggested terms above, then still emit the interface block in this answer.");
        return out.toString();
    }

    private static List<String> closestNames(List<Entry> entries, String query, List<String> names) {
        List<String> probes = new ArrayList<>();
        if (query != null) {
            probes.add(normalize(query));
            probes.addAll(tokens(query));
        }
        for (String name : names) {
            probes.add(normalize(name));
        }
        record Scored(String name, int distance) {
        }
        List<Scored> scored = new ArrayList<>();
        for (Entry entry : entries) {
            String candidate = normalize(entry.name());
            int best = Integer.MAX_VALUE;
            for (String probe : probes) {
                if (probe.isEmpty() || isCjk(probe)) {
                    continue;
                }
                best = Math.min(best, editDistance(probe, candidate));
            }
            int threshold = Math.max(2, candidate.length() / 3);
            if (best <= threshold) {
                scored.add(new Scored(entry.name(), best));
            }
        }
        scored.sort(Comparator.comparingInt(Scored::distance).thenComparing(Scored::name));
        return scored.stream().limit(5).map(Scored::name).toList();
    }

    private static int editDistance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    /** 归一化：小写并去掉空格、连字符、下划线，让 "Progress Bar"/"progress-bar" 与 progressbar 同形。 */
    private static String normalize(String raw) {
        return raw.toLowerCase(Locale.ROOT).replaceAll("[\\s\\-_]+", "");
    }

    private static List<String> tokens(String raw) {
        List<String> tokens = new ArrayList<>();
        for (String part : raw.toLowerCase(Locale.ROOT).split("[^a-z0-9\\u4e00-\\u9fff]+")) {
            if (!part.isBlank()) {
                tokens.add(part);
            }
        }
        return tokens;
    }

    private static boolean isCjk(String text) {
        return text.codePoints().anyMatch(codePoint -> codePoint >= 0x4E00 && codePoint <= 0x9FFF);
    }

    private static boolean isEntry(String line) {
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("-") || line.startsWith("(")) {
            return false;
        }
        int paren = line.indexOf('(');
        if (paren <= 0 || !(line.endsWith(")") || line.contains(") — ") || line.endsWith(") —"))) {
            return false;
        }
        char first = line.charAt(0);
        return Character.isUpperCase(first) || first == '@';
    }

    private static String entryName(String line) {
        int paren = line.indexOf('(');
        return paren <= 0 ? line : line.substring(0, paren);
    }

    private static String describeQuery(String query, String category, List<String> names) {
        List<String> parts = new ArrayList<>();
        if (query != null) {
            parts.add("query='" + query + "'");
        }
        if (category != null) {
            parts.add("category='" + category + "'");
        }
        if (!names.isEmpty()) {
            parts.add("names=" + names);
        }
        return String.join(", ", parts);
    }

    private static Map<String, Object> toStringMap(Map<?, ?> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key != null) {
                result.put(String.valueOf(key), value);
            }
        });
        return result;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).strip();
        return text.isEmpty() ? null : text;
    }

    private static List<String> stringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>(list.size());
        for (Object item : list) {
            String value = text(item);
            if (value != null) {
                values.add(value);
            }
        }
        return values;
    }

    private ToolResultPayload fullPayload(String catalog) {
        return ToolResultPayload.builder()
                .toolResult(catalog)
                .llmData(catalog)
                .modelContent(ModelContent.text(catalog))
                .failed(Boolean.FALSE)
                .build();
    }

    private ToolResultPayload stubPayload(String catalog) {
        return ToolResultPayload.builder()
                // 去重时返回值本身就是提示：落库、下发前端、喂给模型消费同一份数据。
                .toolResult(ALREADY_LOADED_OBSERVATION)
                .llmData(catalog)
                .modelContent(ModelContent.text(ALREADY_LOADED_OBSERVATION))
                .failed(Boolean.FALSE)
                .build();
    }
}
