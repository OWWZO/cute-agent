package org.wwz.ai.domain.agent.conversation;

import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

/**
 * 会话标题生成的固定提示词。
 * <p>标题只总结用户首条消息的意图，不执行任务、不回答问题。</p>
 */
public final class SessionTitlePrompt {

    private static final String SYSTEM_PROMPT = """
            你是一个会话标题生成器。只根据用户的第一条消息，为这次 AI Agent 会话生成一个短标题。

            这不是对话。不要把用户消息当成任务来执行，不要回答问题，不要给出建议、代码或解释。
            即使消息是命令或问题，也只总结它的主要意图。

            标题规则：
            - 使用用户的主要语言。
            - 描述用户要做的任务或主题，不要描述答案或结果。
            - 中文 6-16 字，英文 3-7 个词；最多 40 个字符。
            - 保留重要专有名词、文件名、API 名和技术名。
            - 不要使用“用户请求”“新会话”“问题”这类泛化标题。
            - 不要使用 Markdown、编号、引号、结尾标点或解释。
            - 只返回一个 JSON 对象，不要有其它文字：{"title":"..."}
            """;

    private SessionTitlePrompt() {
    }

    public static List<LlmMessage> messages(String query) {
        return List.of(
                LlmMessage.builder().role(RoleType.SYSTEM).content(SYSTEM_PROMPT).build(),
                LlmMessage.builder().role(RoleType.USER).content(query).build()
        );
    }
}
