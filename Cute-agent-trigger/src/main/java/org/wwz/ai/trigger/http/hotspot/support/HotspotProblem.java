package org.wwz.ai.trigger.http.hotspot.support;

import lombok.Builder;
import lombok.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;

import java.time.Instant;

/**
 * 公开 API 的 Problem JSON 载体；429/503 自动带 Retry-After。
 */
@Value
@Builder
public class HotspotProblem {

    String type;
    String title;
    int status;
    String detail;
    String code;
    String requestId;
    Instant timestamp;
    Integer retryAfterSeconds;

    public static HotspotProblem of(HotspotErrorCode errorCode, String detail, String requestId) {
        Integer retryAfter = switch (errorCode) {
            case RATE_LIMITED, SEARCH_BUSY, BUDGET_EXHAUSTED -> 5;
            default -> null;
        };
        return HotspotProblem.builder()
                .type("about:blank")
                .title(errorCode.title())
                .status(errorCode.httpStatus())
                .detail(detail == null ? errorCode.title() : detail)
                .code(errorCode.code())
                .requestId(requestId)
                .timestamp(Instant.now())
                .retryAfterSeconds(retryAfter)
                .build();
    }

    public ResponseEntity<HotspotProblem> toResponseEntity() {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.valueOf(status));
        if (retryAfterSeconds != null) {
            builder.header("Retry-After", String.valueOf(retryAfterSeconds));
        }
        return builder.body(this);
    }
}
