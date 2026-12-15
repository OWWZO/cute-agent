package org.wwz.ai.domain.agent.conversation;

import org.apache.commons.lang3.StringUtils;

/**
 * 轮次的产品语义来源。
 *
 * <p>这是展示与回放契约，不替代 {@code trigger_source}；
 * 用户输入和后台任务结果必须使用不同 origin，前端不再靠文案或前缀猜。</p>
 */
public final class TurnOrigin {

    public static final String USER_INPUT = "userInput";
    public static final String BACKGROUND_RESULT = "backgroundResult";

    private TurnOrigin() {
    }

    public static String normalize(String value) {
        if (StringUtils.equalsIgnoreCase(BACKGROUND_RESULT, StringUtils.trim(value))) {
            return BACKGROUND_RESULT;
        }
        return USER_INPUT;
    }
}
