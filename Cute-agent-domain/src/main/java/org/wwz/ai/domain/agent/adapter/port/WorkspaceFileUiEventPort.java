package org.wwz.ai.domain.agent.adapter.port;

import java.util.Map;

/**
 * 把会话树内任一 Agent 的 workspace 文件事件发布到根会话观察流。
 *
 * <p>文件产物本来就按根会话作用域登记（{@code fileScopeId}），实时事件必须使用
 * 同一个作用域。父 run 流只代表一次执行，后台或嵌套子 Agent 的事件不能挂在它上面。</p>
 */
public interface WorkspaceFileUiEventPort {

    /**
     * @param rootSessionId 根会话 ID；空白值不产生投递
     * @param fileEventData {@code messageType=file} 的完整事件数据，含 fileInfo 与身份字段
     */
    void publish(String rootSessionId, Map<String, Object> fileEventData);
}
