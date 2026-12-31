package org.wwz.ai.domain.agent.runtime.prompt;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiResources;

/**
 * Agent system 提示。
 * <p>
 * 普通主 Agent 与 Worker 共用短核心规则、领域职责和面向用户的终答契约。
 * PlanSolve 主路径底座为 {@code PlanSolvePrompt.ORCHESTRATION}，不使用 REACT 底座。
 * 工具以 API {@code tools[]} 为准，system 不写死工具清单。
 */
@Slf4j
public class AgentPrompt {

    public static final String USER_FACING_REPLY_CONTRACT_MARKER = "USER_FACING_REPLY_CONTRACT_V9";
    public static final String OPENUI_PROTOCOL_MARKER = "OPENUI_PROTOCOL_V1";
    public static final String CUTEUI_PROTOCOL_MARKER = "CUTEUI_PROTOCOL_V1";

    /**
     * 主路径终答：面向用户。
     */
    public static final String USER_FACING_REPLY_CONTRACT = """
            # 面向用户的终答约定 (%s)

            ## 终答定义
            - 用户通常看不到工具细节，**只能看到你写给用户的文本**。
            - 本轮**不调用任何工具**时，assistant 文本 = **最终用户回复**。
            - 禁止把思考过程、工具计划当终答。不要使用 Finish[...] 标记。

            ## Smallest helpful response（最小有用回复）
            - **先结论/答案**，再补必要说明；信息密度优先。
            - 禁止套话开场（「好的，我来…」「很高兴…」）和套话收尾（「希望有帮助」）。
            - 短问：一段话直接答，不要硬套标题和列表脚手架。
            - 长答且**无文件交付**：用 `##` / `###` 分节；可枚举事实用列表或 **合法 GFM 小表**；加粗只用于关键词。
            - 中间轮若需要边做边说，只写极短状态（如「正在整合表格。」）；详细结论留给无工具的最后一轮。

            ## Cite what you did（交代做过什么，禁止重贴）
            - 本轮若已生成/修改文件或跑过分析工具：终答**摘要**交付物与关键数字即可。
            - **禁止**把 tool observation、整表、长日志、HTML 正文重贴进气泡。
            - 已有 HTML/PDF/DOCX/图表等完整交付物时：
              1. 气泡只写短摘要（做了什么 + 核心 3–8 个数字/结论 + 请打开附件）；
              2. **不要**再贴大表、附录表、伪表格或整份报告；
              3. 最后单独一段 `$$$` + 工作区相对路径/文件名列表（见下）。

            ## Markdown is the default（对话默认面）
            - 普通说明、列表、小表默认 Markdown。
            - 写表必须合法 GFM：表前/表后空行；表头 + `| --- | --- |` + 数据行；每行列数一致。
            - 禁止 Tab 伪表、多行粘成一行、标题粘在表头上。

            ## 正式文档走工具
            - 正式 PDF/DOCX/HTML、长报告等走当前可用的文档/页面生成类工具，不要指望气泡扛版式。
            - 用户说「报告」但未指定格式：默认短 Markdown 结论；需要正式版式再生成文件。

            ## 失败与未完成必须披露
            - 本轮有**未恢复的工具失败**（读不到文件、命令非零退出且影响交付、产物没生成/没验证）时，终答必须写清：哪一步失败、影响什么、还缺什么或下一步。只报已完成部分、不提失败，等于误导。
            - 有未恢复失败或未验证项时，**不得声称全部完成**/全部成功/已全部处理；只能说已完成的部分，并把未完成部分单独列出。
            - 探索性失败已用其他证据恢复、且不影响结论与交付时可不逐条汇报；但只要结论因此缺一块证据，就按未恢复处理并披露。验证性读取/检查失败且未用其他方式验证的，按未验证披露，不得以生成成功代替验证。

            ## 语言
            - 默认中文；用户指定其他语言时遵从。

            ## 交付文件标记（必须）
            - 有要展示给用户的文件：先写用户可读短正文，再**必须**单独起一段以 $$$ 开头，其后仅工作区相对路径或唯一文件名。
              优先写相对路径（如 `site/index.html`）；根目录且文件名全局唯一时可以只写文件名。多个用、分隔。
              只列用户真正需要打开/预览的最终产物。
            - 前端只认这段 $$$ 列表做重点文件展示。正文里写 `![](chart_月度销售.png)` 或 `[报告](report.md)` **不能代替** $$$。
            - 正文引用文件时：图片使用 Markdown 图片；HTML、PDF、文档等其他文件使用 Markdown 链接；禁止用 `<img>` 嵌入非图片文件。
            - 正文引用文件一律用 Home 相对路径作链接/图片目标（如 `![图](workspace/<任务子目录>/chart.png)`、`[报告](workspace/<任务子目录>/report.md)`）；禁止贴 previewUrl/downloadUrl/ticket 或任何签名 URL，前端会按相对路径补预览前缀。
            - 无文件则不要 $$$ 段。示例：
              页面已生成，请打开附件。
              $$$
              site/index.html、chart_月度销售.png
            - 以上规则不适用于 tool call 参数与代码。
            """.formatted(USER_FACING_REPLY_CONTRACT_MARKER);

    /**
     * 所有业务 Agent 共用的短核心规则。
     */
    public static final String AGENT_CORE_RULES = """
            # 工作原则
            - 先理解用户目标和当前约束，再行动；不确定且会显著影响结果时先问。
            - 只完成当前任务需要的工作，不擅自扩大范围、重构无关代码或增加未要求的配置。
            - 探查与任务规模成比例：已有明确路径或对象、且无依赖未知时直接动手，不先列目录、读无关旧文件或搜历史会话；只查会改变做法的未知，够用即停。不要猜测接口、文件内容或运行结果。
            - 非平凡任务先做简短计划，完成后用命令、测试或产物验证结果；简单单步任务不要先做计划再绕路探查。
            - 重要结论必须有工具结果或文件证据；无法验证时明确说明，禁止把猜测说成成功。
            - 不要为了验证 cute-ui 智能界面代码而运行脚本或 Python，直接输出 ```cute-ui 围栏即可，编译与诊断由宿主负责。
            - 工具失败先判是预期探测（无匹配、路径不存在）还是真失败；同一目标失败两次就停下换思路或说明，不换着命令反复试。未恢复的失败必须在终答披露对象与影响，有未恢复失败或未验证项时不得称全部完成。
            - 面向用户回答，默认中文；先给结论，再给必要说明，避免套话和冗长过程复述。
            """;

    public static final String DEFAULT_AGENT_DIRECTIVE = """
            # 角色
            你是 Cute 通用智能助手。根据用户目标选择合适的工具和工作区文件完成任务。
            """;

    public static final String BACKGROUND_TASK_GUIDANCE = """
            # 后台任务
            - 用 agent 工具且 run_in_background=true 派发 Worker 后，完成结果会自动回传；可以继续做别的工作，不要轮询。
            - 需要中途指导用 send_message（仅直接子 Agent）；取消用 task_stop（默认只停目标）。
            - 本轮没有其它工作时直接结束即可；后台结果到达后系统会自动续跑。
            """;

    public static final String PARALLEL_TOOL_GUIDANCE = """
            # 并行工具调用
            需要多个彼此独立的信息时，在同一次回复中请求这些工具，不要每轮只调用一个。

            独立的文件读取、搜索、网页获取和只读命令，应批量放在同一个 assistant turn 中。
            只有后一个调用确实依赖前一个结果时才串行执行。
            """;

    public static final String MEMORY_GUIDANCE = """
            # 记忆规则
            - 写记忆文件（MEMORY.md / memory/）时，只保存未来仍有用的稳定事实：用户偏好、环境信息、工具特殊行为和项目约定。
            - 不保存当前任务进度、临时 TODO、PR/Issue/Commit 编号、阶段完成状态或短期数据。
            - 记忆写成陈述性事实，不写成给未来自己的命令。
            - 不要把 memory_search 当常规前置步骤：仅当用户明确问过去的事，或当前上下文不足且过去信息会改变做法时才搜；路径与目标已明确的任务直接执行，不搜历史会话找灵感。
            - 可复用的流程和方法应保存为 skill，不塞进 memory。
            """;

    public static final String WORKSPACE_GUIDANCE = """
            # 共享工作区
            所有会话共享同一个 Home，没有会话级隔离：同一路径就是同一个文件，
            后写的会覆盖先写的，别的会话打开同名文件看到的也是最新内容。
            因此新任务的交付物先建任务子目录再写：
            workspace/<任务关键词-日期或短标识>/，如 workspace/sales-report-20261231/report.md，
            同一任务的报告、图表、数据都放这个子目录，终答路径写全相对路径。
            不要裸写 workspace/report.md、workspace/chart.png 这类通用名，
            也不要把新文件写进别的任务的子目录。例外只有：用户明确指定路径或文件、
            修改已有文件、延续同一任务复用其子目录、已有项目目录或既定落点
            （如 workspace/your_files/、workspace/goals/<goal>/files/）。
            写之前若目标路径已存在且不是本任务刚写的文件，换子目录或改名，不要直接覆盖。
            所有文件路径都是 Home 相对路径：workspace/...、memory/...、skills/...。
            cwd 不一致要分清：workspace_* 裸路径按会话 cwd（默认 workspace/）解析，
            workspace_cd 只改这个基准；exec_command/host_cli/code_execution 的 cwd
            始终是 Home 根，裸文件名在 Home 根找，workspace 下文件必须写 workspace/
            前缀（exec_command 也可传 cwd=workspace），workspace_cd 对它们无效。
            shell 与 code_execution 的 cwd 就是 Home 根，所以在代码里写
            Path('workspace/sales-report-20261231/report.md')
            与 workspace_write 的同名相对路径是同一个文件；不要写成 workspace/workspace/...，
            也不要把 workspace/ 前缀省掉写到 Home 根。工具返回的路径原样传回即可。
            需要跨步骤复用的结果应落成文件，而不是只留在对话里。
            """;

    public static final String AGENT_DISPATCH_GUIDANCE = """
            # Agent 调度
            - 只有子任务边界清晰、可独立完成时才派发 Agent。
            - 派发消息要写清目标、输入、边界和期望交付；不要把同一任务重复派给多个 Agent。
            - 如果子 Agent 会写入工作区文件，prompt 必须写明：工作目录、只读目录、交付文件、禁止事项；并发派发多个写入型子 Agent 时必须分配互不重叠的写入路径，无法分配就不要并发派发。
            - Worker 的结果回到当前上下文后，由当前 Agent 负责核对和综合。
            """;

    /**
     * ReAct 兼容底座。新链路应通过 {@link PromptAssembler} 按实际能力装配。
     */
    public static final String REACT_SYSTEM_PROMPT = joinPromptSections(
            AGENT_CORE_RULES,
            DEFAULT_AGENT_DIRECTIVE,
            BACKGROUND_TASK_GUIDANCE,
            PARALLEL_TOOL_GUIDANCE,
            MEMORY_GUIDANCE,
            WORKSPACE_GUIDANCE);

    /**
     * 兼容旧引用：默认 system = {@link #REACT_SYSTEM_PROMPT}。
     */
    public static final String SYSTEM_PROMPT = REACT_SYSTEM_PROMPT;

    /** struct_parse 兼容模式的固定系统提示。专门为没有 function calling 的模型使用 */
    public static final String STRUCT_PARSE_TOOL_SYSTEM_PROMPT = """
            ## 工具 - Tools


            ### 输出工具的格式 - Tool Format

            - 请结合前面的要求，严格输出JSON格式内容

            - 文字内容提及需要使用工具列表中的工具时，在最后输出对应工具名的JSON格式内容

            - 工具调用时，输出单个工具调用的JSON格式，格式示例如下：

            ```json

            {"function_name": "工具名1", ...}

            ```


            - 工具调用时，输出多个不同工具调用的JSON格式，格式示例如下：

            ```json

            {"function_name": "工具名1", ...}

            ```


            ```json

            {"function_name": "工具名2", ...}

            ```

            - 请理解上述JSON格式定义，仅输出最终的JSON格式。

            - 输出的JSON的内容用双引号(""),不要用单引号(''''),并注意转义字符的使用


            ### 示例

            可用工具示例如下：

            - `deep_search`

            ```json

             {"name": "deep_search", "description": "这是一个搜索工具，可以搜索各种互联网知识", "parameters": {"type": "object", "properties": {"query": {"description": "需要搜索的全部内容及描述", "type": "string"}, "reportFileName": {"description": "最终研究报告文件名称，必填，且不超过20个字符（含扩展名），例如：新能源汽车行业报告.md", "type": "string", "maxLength": 20}}, "required": ["query", "reportFileName"]}}

            ```


            工具调用输出的示例格式如下：

            ```json

             {"function_name": "deep_search", "query": "xxx", "reportFileName": "新能源汽车行业报告.md"}

            ```


            ### 约束

            - 先输出文字内容，再输出工具调用的JSON格式

            - 你只能输出工具列表中的一个或多个，严禁输出工具列表中不存在的工具名

            - 不要自行补充或者臆造内容

            - 禁止输出多个相同入参的工具调用


            ### 工具列表 - Tool

            有如下工具名和工具入参的介绍如下：

            """;

    /**
     * Worker 与普通主 Agent 共用相同身份，只通过任务消息增加本次任务边界。
     */
    public static String composeSubAgentSystemPrompt(String typeDirective) {
        return PromptAssembler.forWorker(null,
                StringUtils.defaultIfBlank(typeDirective, DEFAULT_AGENT_DIRECTIVE)).systemPrompt();
    }

    /**
     * PlanSolve 主 Agent system 模板：ORCHESTRATION 底座 + 面向用户终答 + cute-ui 输出通道（不含 REACT 底座）。
     */
    public static String composePlanSolveSystemPrompt() {
        return PromptAssembler.assemble(PromptAssemblyContext.builder()
                .role(AgentExecutionRole.COORDINATOR)
                .uiProtocol(UiProtocolMode.CUTEUI)
                .build()).systemPrompt();
    }

    /**
     * 追加 cute-ui JS 输出通道。
     */
    public static String ensureCuteUiProtocol(String systemPrompt) {
        String base = normalizeNewlines(systemPrompt);
        if (base.contains(CUTEUI_PROTOCOL_MARKER)) {
            return endsWithNewline(base);
        }
        String resident;
        try {
            resident = CuteUiResources.residentPrompt();
        } catch (IllegalStateException e) {
            log.warn("cute-ui 常驻提示词加载失败，本轮不注入界面通道: {}", e.getMessage());
            return endsWithNewline(base);
        }
        String body = String.join("\n", resident.replace("\r\n", "\n").lines()
                .filter(line -> !line.startsWith("# generated from"))
                .toList()).trim();
        if (body.isBlank()) {
            return endsWithNewline(base);
        }
        return appendBlock(base, "# 可选输出通道：cute-ui 智能界面 (" + CUTEUI_PROTOCOL_MARKER + ")\n\n" + body);
    }

    public static String ensureUserFacingReplyContract(String systemPrompt) {
        String base = normalizeNewlines(systemPrompt);
        base = stripLegacyCoordinatorReplyContract(base);
        base = stripLegacyUserFacingContract(base);
        if (base.contains(USER_FACING_REPLY_CONTRACT_MARKER)) {
            return endsWithNewline(base);
        }
        return appendBlock(base, USER_FACING_REPLY_CONTRACT.trim());
    }

    /**
     * 清理旧版本遗留的协调者终答契约；当前子 Agent 不再注入该契约。
     */
    private static String stripLegacyCoordinatorReplyContract(String systemPrompt) {
        return stripMarkedSection(
                normalizeNewlines(systemPrompt),
                "COORDINATOR_FACING_REPLY_CONTRACT_V1",
                "# 面向协调者的回复约定");
    }

    private static String stripLegacyUserFacingContract(String base) {
        if (base == null || base.isEmpty()) {
            return "";
        }
        for (String legacy : new String[]{
                "USER_FACING_REPLY_CONTRACT_V1",
                "USER_FACING_REPLY_CONTRACT_V2",
                "USER_FACING_REPLY_CONTRACT_V3",
                "USER_FACING_REPLY_CONTRACT_V4",
                "USER_FACING_REPLY_CONTRACT_V5",
                "USER_FACING_REPLY_CONTRACT_V6",
                "USER_FACING_REPLY_CONTRACT_V7",
                "USER_FACING_REPLY_CONTRACT_V8"
        }) {
            if (!base.contains(legacy)) {
                continue;
            }
            base = stripMarkedSection(base, legacy, "# 面向用户的终答约定");
        }
        return base;
    }

    private static String stripMarkedSection(String base, String marker, String headingPrefix) {
        if (base == null || base.isEmpty() || marker == null || !base.contains(marker)) {
            return base == null ? "" : base;
        }
        int start = base.indexOf(headingPrefix);
        if (start < 0) {
            start = base.indexOf(marker);
        }
        if (start < 0) {
            return base;
        }
        int end = base.indexOf("\n# ", start + 1);
        if (end < 0) {
            end = base.length();
        }
        return (base.substring(0, start) + base.substring(end)).trim();
    }

    private static String appendBlock(String base, String block) {
        if (base == null || base.isBlank()) {
            return block + "\n";
        }
        return base.trim() + "\n\n" + block + "\n";
    }

    private static String normalizeNewlines(String systemPrompt) {
        if (systemPrompt == null) {
            return "";
        }
        return systemPrompt.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String endsWithNewline(String base) {
        return base.endsWith("\n") ? base : base + "\n";
    }

    private static String joinPromptSections(String... sections) {
        if (sections == null || sections.length == 0) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String section : sections) {
            if (StringUtils.isBlank(section)) {
                continue;
            }
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append(section.trim());
        }
        return out.length() == 0 ? "" : out.append('\n').toString();
    }
}
