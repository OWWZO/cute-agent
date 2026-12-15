package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;

import java.time.LocalDateTime;

/**
 * 创建 run 的命令对象。
 * <p>{@code requestId} 为必填：为空时 {@code AgentExecutionRecorderImpl#createRun} 直接返回
 * {@code null}，整次 run 不会落账本。{@code runUid} 为空时回退为 {@code requestId}。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DialogueRunStartRecord {

    private String runUid;

    private String requestId;

    /** 用户可见轮次ID；为空时由 createRun 回退为 requestId。 */
    private String turnId;

    /** 客户端幂等命令ID；为空表示旧客户端，不做命令级幂等。 */
    private String clientCommandId;

    private String sessionId;

    private String userId;

    private String entryAgent;

    /** 本次 run 的触发来源；后台唤醒轮用于稳定派生 runKind。 */
    private String triggerSource;

    /** 轮次产品语义来源：userInput / backgroundResult；为空时按 userInput。 */
    private String turnOrigin;

    /** 后台结果轮的展示元数据；仅 backgroundResult 写入。 */
    private TurnOriginMeta originMeta;

    /** 原始用户输入，可能含 PII / 密钥，禁止进入 toString。 */
    @ToString.Exclude
    private String queryText;

    private LocalDateTime startedAt;
}
