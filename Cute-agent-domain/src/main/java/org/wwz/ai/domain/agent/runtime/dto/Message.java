package org.wwz.ai.domain.agent.runtime.dto;



import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 大模型交互的统一消息模型
 * 核心作用：封装与LLM（大语言模型）交互的所有消息类型，兼容「多角色对话、工具调用、多模态（图文）」场景，
 * 是智能体与大模型之间数据传输的标准化载体。
 *
 * 设计特点：
 * 1. 采用Builder模式（@Builder）：支持灵活构建不同类型的消息（如带图片的用户消息、带工具调用的助手消息）；
 * 2. 静态工厂方法：封装不同角色消息的创建逻辑，简化调用（无需手动设置role）；
 * 3. 多模态支持：内置 modelContent 内容块，适配图文混合的消息交互；
 * 4. 工具调用适配：内置toolCallId/toolCalls字段，支撑ReAct范式的工具调用流程。
 *
 * @author wwz
 * @date 2026-02-18
 */
@Data // Lombok注解：自动生成getter/setter/toString/equals/hashCode等方法
@Builder // Lombok注解：支持链式构建消息对象（如Message.builder().role(RoleType.USER).content("你好").build()）
@NoArgsConstructor // Lombok注解：生成无参构造方法
@AllArgsConstructor // Lombok注解：生成全参构造方法
public class Message {

    public static final String MODEL_ONLY_KIND_BACKGROUND_NOTIFICATION = "background_notification";
    public static final String MODEL_ONLY_KIND_EXTERNAL_EVENT = "external_event";

    /**
     * 消息角色（核心标识）
     * 枚举值（RoleType）：
     * - USER：用户消息（大模型的输入，如用户的问题、指令）；
     * - SYSTEM：系统消息（大模型的核心指令，如角色定义、执行规则）；
     * - ASSISTANT：助手消息（大模型的输出，如回答、思考过程、工具调用指令）；
     * - TOOL：工具消息（工具执行结果的反馈，供大模型后续思考参考）；
     * 用途：大模型根据角色区分消息类型，执行不同的处理逻辑。
     */
    private RoleType role;

    /** 工作记忆历史的来源锚点，不参与模型语义。 */
    private String originMessageKey;

    /**
     * 仅模型可见：随工作记忆持久化、参与下一轮 hydrate，但不进入用户可见 transcript，
     * 也不被 LTM / session_search 采集。后台任务完成通知、附件清单等使用。
     */
    private Boolean modelOnly;

    /**
     * 仅模型可见消息的分类；为空时按后台任务通知处理，兼容历史 working_memory 行。
     */
    private String modelOnlyKind;

    /**
     * 消息文本内容
     * 用途：
     * - USER/SYSTEM：存储用户问题/系统指令文本；
     * - ASSISTANT：存储大模型的思考过程/回答文本；
     * - TOOL：存储工具执行的结果文本；
     * 示例：
     * - USER："帮我分析这款产品的市场竞争力"；
     * - ASSISTANT："需要调用市场检索工具获取竞品数据，工具调用参数如下：..."。
     */
    @ToString.Exclude
    private String content;

    /**
     * 模型原生 CoT / reasoning_content（与 content 独立）。
     * DeepSeek / Qwen3 等推理模型在 tool-call 轮次回传时需要此字段。
     */
    @ToString.Exclude
    private String reasoningContent;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ModelContent modelContent;

    /**
     * 工具调用ID（唯一标识）
     * 用途：
     * 1. 关联「助手消息的工具调用请求」与「工具消息的执行结果」；
     * 2. 多工具并行调用时，通过该ID区分不同工具的执行结果；
     * 仅在RoleType.TOOL类型消息中有效。
     */
    private String toolCallId;

    /**
     * 工具调用列表
     * 用途：存储大模型返回的待执行工具指令（包含工具名称、参数等）；
     * 仅在RoleType.ASSISTANT类型消息中有效（思考阶段返回的工具调用决策）；
     * 场景：ReAct范式中，助手消息携带该列表，智能体根据列表执行对应工具。
     */
    private List<ToolCall> toolCalls;

    /**
     * Responses 协议的隐藏续接状态。只允许协议适配层读取，不进入公开消息、
     * 时间线、日志或 LTM；Chat Completions 始终为 null。
     */
    @JsonIgnore
    @ToString.Exclude
    private String providerStateJson;

    /**
     * 从已有消息重建时保留全部字段，避免新增字段在压缩/审计投影中静默丢失。
     */
    public static MessageBuilder copyOf(Message src) {
        return Message.builder()
                .role(src.getRole())
                .originMessageKey(src.getOriginMessageKey())
                .modelOnly(src.getModelOnly())
                .modelOnlyKind(src.getModelOnlyKind())
                .content(src.getContent())
                .reasoningContent(src.getReasoningContent())
                .modelContent(src.getModelContent())
                .toolCallId(src.getToolCallId())
                .toolCalls(src.getToolCalls())
                .providerStateJson(src.getProviderStateJson());
    }

    /**
     * 静态工厂方法：创建用户消息（最常用）
     * @param content  用户输入的文本内容（必填）
     * @param imageDataUrl  图片 data URL（可选，无图片传 null）
     * @return Message  用户角色消息对象（role=USER）
     * 示例：Message.userMessage("帮我分析这张商品图片", base64Str);
     */
    public static Message userMessage(String content, String imageDataUrl) {
        return userMessage(content, imageDataUrl, null);
    }

    /** 重建已持久化消息时保留跨投影的来源锚点。 */
    public static Message userMessage(String content, String imageDataUrl, String originMessageKey) {
        return Message.builder()
                .role(RoleType.USER)
                .content(content)
                .modelContent(withOptionalImage(content, imageDataUrl))
                .originMessageKey(originMessageKey)
                .build();
    }

    public static Message userMessage(ModelContent modelContent) {
        return Message.builder()
                .role(RoleType.USER)
                .content(modelContent == null ? "" : modelContent.text())
                .modelContent(modelContent)
                .build();
    }

    /**
     * 静态工厂方法：创建系统消息（核心指令）
     * @param content  系统指令文本（必填，如角色定义、执行规则）
     * @param imageDataUrl  图片 data URL（可选，极少使用）
     * @return Message  系统角色消息对象（role=SYSTEM）
     * 示例：Message.systemMessage("你是一名电商市场分析师，严格按照SOP生成报告", null);
     */
    /** 仅模型可见的 USER 消息（后台任务完成通知）。 */
    public static Message modelOnlyUserMessage(String content) {
        return modelOnlyUserMessage(content, MODEL_ONLY_KIND_BACKGROUND_NOTIFICATION);
    }

    /** 仅模型可见的 USER 消息，按用途写入稳定分类。 */
    public static Message modelOnlyUserMessage(String content, String kind) {
        return Message.builder()
                .role(RoleType.USER)
                .content(content)
                .modelOnly(true)
                .modelOnlyKind(kind)
                .build();
    }

    public static Message systemMessage(String content, String imageDataUrl) {
        return systemMessage(content, imageDataUrl, null);
    }

    public static Message systemMessage(String content, String imageDataUrl, String originMessageKey) {
        return Message.builder()
                .role(RoleType.SYSTEM)
                .content(content)
                .modelContent(withOptionalImage(content, imageDataUrl))
                .originMessageKey(originMessageKey)
                .build();
    }

    /**
     * 静态工厂方法：创建助手消息（大模型输出）
     * @param content  大模型返回的文本内容（必填，如回答、思考过程）
     * @param imageDataUrl  图片 data URL（可选，大模型返回图文回答时使用）
     * @return Message  助手角色消息对象（role=ASSISTANT）
     * 示例：Message.assistantMessage("以下是产品市场竞争力分析...", null);
     */
    public static Message assistantMessage(String content, String imageDataUrl) {
        return assistantMessage(content, null, imageDataUrl, null);
    }

    public static Message assistantMessage(String content, String reasoningContent, String imageDataUrl) {
        return assistantMessage(content, reasoningContent, imageDataUrl, null);
    }

    public static Message assistantMessage(String content,
                                           String reasoningContent,
                                           String imageDataUrl,
                                           String originMessageKey) {
        return Message.builder()
                .role(RoleType.ASSISTANT)
                .content(content)
                .reasoningContent(reasoningContent)
                .modelContent(withOptionalImage(content, imageDataUrl))
                .originMessageKey(originMessageKey)
                .build();
    }

    public static Message assistantMessage(ModelContent modelContent) {
        return Message.builder()
                .role(RoleType.ASSISTANT)
                .content(modelContent == null ? "" : modelContent.text())
                .modelContent(modelContent)
                .build();
    }

    /**
     * 静态工厂方法：创建工具消息（工具执行结果反馈）
     * @param content  工具执行结果文本（必填，如检索到的竞品数据）
     * @param toolCallId  工具调用ID（必填，关联对应的助手消息工具调用）
     * @param imageDataUrl  图片 data URL（可选，工具返回图片结果时使用）
     * @return Message  工具角色消息对象（role=TOOL）
     * 示例：Message.toolMessage("竞品A的市场份额为20%", "call_123", null);
     */
    public static Message toolMessage(String content, String toolCallId, String imageDataUrl) {
        return toolMessage(content, toolCallId, imageDataUrl, null);
    }

    public static Message toolMessage(String content,
                                      String toolCallId,
                                      String imageDataUrl,
                                      String originMessageKey) {
        return Message.builder()
                .role(RoleType.TOOL)
                .content(content)
                .toolCallId(toolCallId)
                .modelContent(withOptionalImage(content, imageDataUrl))
                .originMessageKey(originMessageKey)
                .build();
    }

    public static Message toolMessage(ModelContent modelContent,
                                      String toolCallId) {
        return toolMessage(modelContent, toolCallId, null);
    }

    public static Message toolMessage(ModelContent modelContent,
                                      String toolCallId,
                                      String originMessageKey) {
        return Message.builder()
                .role(RoleType.TOOL)
                .content(modelContent == null ? "" : modelContent.text())
                .toolCallId(toolCallId)
                .modelContent(modelContent)
                .originMessageKey(originMessageKey)
                .build();
    }

    /**
     * 静态工厂方法：从工具调用列表创建助手消息（ReAct范式核心）
     * @param content  助手思考过程文本（必填，如"需要调用市场检索工具获取数据"）
     * @param toolCalls  待执行的工具调用列表（必填，包含工具名称、参数）
     * @return Message  携带工具调用的助手消息（role=ASSISTANT，toolCalls非空）
     * 场景：大模型思考后决定调用工具，通过该方法创建包含工具调用指令的助手消息。
     */
    public static Message fromToolCalls(String content, List<ToolCall> toolCalls) {
        return fromToolCalls(content, null, toolCalls, null);
    }

    public static Message fromToolCalls(String content, String reasoningContent, List<ToolCall> toolCalls) {
        return fromToolCalls(content, reasoningContent, toolCalls, null);
    }

    public static Message fromToolCalls(String content,
                                        String reasoningContent,
                                        List<ToolCall> toolCalls,
                                        String originMessageKey) {
        return Message.builder()
                .role(RoleType.ASSISTANT)
                .content(content)
                .reasoningContent(reasoningContent)
                .toolCalls(toolCalls)
                .originMessageKey(originMessageKey)
                .build();
    }

    private static ModelContent withOptionalImage(String content, String imageDataUrl) {
        if (StringUtils.isBlank(imageDataUrl)) {
            return null;
        }
        List<ModelContentBlock> blocks = new ArrayList<>();
        blocks.add(new TextBlock(StringUtils.defaultString(content)));
        blocks.add(new ImageBlock(mediaTypeFromDataUrl(imageDataUrl), imageDataUrl, null));
        return ModelContent.of(blocks);
    }

    private static String mediaTypeFromDataUrl(String dataUrl) {
        if (StringUtils.startsWithIgnoreCase(dataUrl, "data:")) {
            int semicolon = dataUrl.indexOf(';');
            if (semicolon > 5) {
                return dataUrl.substring(5, semicolon);
            }
        }
        return "image/png";
    }
}
