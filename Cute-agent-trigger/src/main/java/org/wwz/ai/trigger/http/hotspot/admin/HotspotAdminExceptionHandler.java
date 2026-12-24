package org.wwz.ai.trigger.http.hotspot.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.trigger.http.hotspot.support.HotspotAdminResponse;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

/**
 * 后台接口统一错误包装：复用 Response<T>，不返回堆栈与上游密钥。
 */
@Slf4j
@RestControllerAdvice(basePackageClasses = HotspotAdminExceptionHandler.class)
public class HotspotAdminExceptionHandler {

    @ExceptionHandler(HotspotException.class)
    public ResponseEntity<Response<Object>> handleHotspot(HotspotException e) {
        HotspotErrorCode code = e.getErrorCode();
        return ResponseEntity.status(code.httpStatus())
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(HotspotAdminResponse.error(code, e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Response<Object>> handleInvalid(Exception e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(HotspotAdminResponse.error(HotspotErrorCode.INVALID_REQUEST, "请求参数不正确"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Response<Object>> handleUnexpected(Exception e) {
        log.error("Hotspot admin request failed", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(HotspotAdminResponse.error(HotspotErrorCode.INTERNAL_ERROR, "服务内部错误"));
    }
}
