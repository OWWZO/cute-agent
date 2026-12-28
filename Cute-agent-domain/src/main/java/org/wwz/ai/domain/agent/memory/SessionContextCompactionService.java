package org.wwz.ai.domain.agent.memory;

import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.llm.ContextTokenTracker;
import org.wwz.ai.domain.agent.runtime.llm.PromptShape;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.List;

/**
 * 会话工作记忆压缩服务。
 * 入口时机：
 * 1) applyIfNeeded 保留兼容，不再由 case 层 pre-run 调用
 * 2) BaseAgent 每 step 主模型调用前（mid-run）——第一次真正压缩检查
 * 3) compactNow 用户手动触发：只绕过阈值，其余流水线与自动压缩完全一致
 * 压缩按 memoryScope 隔离，默认 main。
 */
public interface SessionContextCompactionService {

    /**
     * mid-run flush 所需的父回合对齐信息（Hermes prompt-cache parity）。
     */
    record LtmFlushParity(
            String parentModel,
            String parentSystemPrompt,
            ToolCollection parentTools,
            LtmOwner owner
    ) {
        public static LtmFlushParity of(String model,
                                        String system,
                                        ToolCollection tools,
                                        LtmOwner owner) {
            return new LtmFlushParity(model, system, tools, owner);
        }

        /**
         * 兼容旧调用点：没有父模型时无法保证前缀缓存，压缩会回退到 serialized-middle 路径。
         */
        public static LtmFlushParity of(String system, ToolCollection tools, LtmOwner owner) {
            return new LtmFlushParity(null, system, tools, owner);
        }
    }

    /**
     * 若超阈值则压缩。默认 main scope。
     * <p>失败契约：鉴权、配额等永久失败返回入口快照并记录 {@code abort-unchanged}；
     * 超时、限流、网络等临时失败显式降级为 local-fallback / drop-oldest。
     * 两种结果都必须写入审计事件，不能一方面宣称 drop-oldest、另一方面静默保留原上下文。</p>
     */
    default List<Message> applyIfNeeded(String sessionId, String requestId, List<Message> messages) {
        return applyIfNeeded(sessionId, WorkingMemoryScopes.MAIN, requestId, messages);
    }

    /**
     * 若超阈值则按给定 scope 压缩；未压缩时原样返回入参。
     * <p><b>列表所有权：</b>实现不得原地修改 {@code messages}；未发生压缩时返回入参本身
     * （同一实例或等值列表），发生压缩时返回新的 List。调用方以「返回值与入参相同或相等」
     * 判断本轮是否压缩，原地修改会被误判为未变化。</p>
     */
    List<Message> applyIfNeeded(String sessionId, String memoryScope, String requestId, List<Message> messages);

    /**
     * mid-run 压缩：可单独开关；默认 main scope。
     */
    default List<Message> applyIfNeededMidRun(String sessionId, String requestId, List<Message> messages) {
        return applyIfNeededMidRun(sessionId, WorkingMemoryScopes.MAIN, requestId, messages, null);
    }

    default List<Message> applyIfNeededMidRun(String sessionId,
                                              String memoryScope,
                                              String requestId,
                                              List<Message> messages) {
        return applyIfNeededMidRun(sessionId, memoryScope, requestId, messages, null);
    }

    default List<Message> applyIfNeededMidRun(String sessionId,
                                              String memoryScope,
                                              String requestId,
                                              List<Message> messages,
                                              LtmFlushParity flushParity) {
        return applyIfNeededMidRun(sessionId, memoryScope, requestId, messages, flushParity, null, null);
    }

    /**
     * mid-run 压缩的唯一实现点：短重载都委托到这里。
     * <p>实现必须覆写本方法；{@code flushParity}/{@code promptShape}/{@code tokenSnapshot}
     * 是 Hermes prompt-cache 对齐所需的 mid-run 上下文，不得静默丢弃。</p>
     * <p>上述三个上下文参数均可为 {@code null}：3/4/5 参重载会以 {@code null} 传入缺失项。
     * 实现必须逐项判空；缺失时按「无该上下文」处理并回退到本地估算，不得直接解引用。</p>
     * <p><b>列表所有权：</b>与 {@code applyIfNeeded} 相同——不得原地修改入参；
     * 未压缩时原样返回入参，压缩时返回新的 List。</p>
     */
    List<Message> applyIfNeededMidRun(String sessionId,
                                      String memoryScope,
                                      String requestId,
                                      List<Message> messages,
                                      LtmFlushParity flushParity,
                                      PromptShape promptShape,
                                      ContextTokenTracker.Snapshot tokenSnapshot);

    /**
     * 手动压缩结果。before/after 只计消息链 token（不含 system/tools 固定段），
     * 供调用方把对话段占用换成压缩后估算；固定段沿用上一份占用分段。
     * compacted=false 时 strategy 可能为 abort-unchanged / micro-only 或 null，
     * reason 给出机器可读原因（nothing-to-compact / compaction-disabled / 失败信息）。
     */
    record ManualCompactionOutcome(
            boolean compacted,
            String strategy,
            int beforeTokens,
            int afterTokens,
            String reason) {
    }

    /**
     * 手动立即压缩：加载该 scope 的 READY 消息链并强制走完整流水线
     * （micro / LTM pre-compact / 熔断 / 落库 / 审计与自动压缩一致），
     * 唯一差别是绕过阈值判断。无可压缩内容或永久失败时不改投影，
     * 以 compacted=false + reason 返回，不抛异常冒充成功。
     */
    default ManualCompactionOutcome compactNow(String sessionId, String memoryScope, String requestId) {
        throw new UnsupportedOperationException("manual compaction not supported");
    }
}
