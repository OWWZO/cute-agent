package org.wwz.ai.trigger.http.hotspot.support;

import org.wwz.ai.api.response.Response;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;

/**
 * 后台接口统一 Response<T> 包装。
 */
public final class HotspotAdminResponse {

    private static final String SUCCESS_CODE = "0000";

    private HotspotAdminResponse() {
    }

    public static <T> Response<T> ok(T data) {
        return Response.<T>builder()
                .code(SUCCESS_CODE)
                .info("成功")
                .data(data)
                .build();
    }

    public static <T> Response<T> error(HotspotErrorCode errorCode, String detail) {
        return Response.<T>builder()
                .code(errorCode.code())
                .info(detail == null ? errorCode.title() : detail)
                .build();
    }
}
