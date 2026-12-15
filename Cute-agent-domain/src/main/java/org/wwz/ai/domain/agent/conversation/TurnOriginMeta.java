package org.wwz.ai.domain.agent.conversation;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;

/**
 * 后台结果轮的有界展示元数据。
 *
 * <p>只放来源、代表任务与展示标题，不把任务结果或 prompt 塞进 turn header。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TurnOriginMeta {

    public static final String SOURCE_SUBAGENT = "subagent";
    public static final String SOURCE_BASH = "bash";
    public static final String SOURCE_GENERIC = "generic";

    private String backgroundSource;
    private String workId;
    private String title;

    public static TurnOriginMeta parseJson(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        try {
            JSONObject json = JSON.parseObject(raw);
            if (json == null) {
                return null;
            }
            String backgroundSource = StringUtils.trimToNull(json.getString("backgroundSource"));
            String workId = StringUtils.trimToNull(json.getString("workId"));
            String title = StringUtils.trimToNull(json.getString("title"));
            if (backgroundSource == null && workId == null && title == null) {
                return null;
            }
            return TurnOriginMeta.builder()
                    .backgroundSource(backgroundSource)
                    .workId(workId)
                    .title(title)
                    .build();
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
