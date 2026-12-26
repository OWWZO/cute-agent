package org.wwz.ai.domain.hotspot.model;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.AnalysisOrigin;
import org.wwz.ai.types.hotspot.enums.Relevance;

import java.math.BigDecimal;
import java.time.Instant;

@Value
@Builder
public class Analysis {
    Long id;
    String articleId;
    int inputRevision;
    AnalysisOrigin origin;
    String model;
    String promptVersion;
    Object receiptIds;
    Relevance relevance;
    String category;
    Object tags;
    Object subjects;
    String titleZh;
    String summaryZh;
    String reasonZh;
    BigDecimal score;
    Boolean selected;
    Object output;
    Instant createdAt;

    /**
     * 分析结果的范围标记：新数据写在顶层 scope；旧数据可能只落在 copy.scope。
     */
    public static String analysisScope(Object output) {
        if (output == null) {
            return null;
        }
        JSONObject json;
        if (output instanceof JSONObject value) {
            json = value;
        } else if (output instanceof String text) {
            json = text.isBlank() ? null : JSON.parseObject(text);
        } else {
            json = JSON.parseObject(JSON.toJSONString(output));
        }
        if (json == null) {
            return null;
        }
        String scope = json.getString("scope");
        if (scope != null) {
            return scope;
        }
        JSONObject copy = json.getJSONObject("copy");
        return copy == null ? null : copy.getString("scope");
    }
}
