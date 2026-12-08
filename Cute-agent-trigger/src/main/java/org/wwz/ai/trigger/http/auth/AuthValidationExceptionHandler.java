package org.wwz.ai.trigger.http.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.stream.Collectors;

/**
 * 把 Bean Validation 的字段错误转换成项目统一的 Response 结构。
 */
@RestControllerAdvice(assignableTypes = AuthController.class)
public class AuthValidationExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> handle(MethodArgumentNotValidException error) {
        String detail = error.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> fieldError.getField() + " " + fieldError.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ResponseEntity.badRequest().body(Response.<Void>builder()
                .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                .info(detail.isBlank() ? ResponseCode.ILLEGAL_PARAMETER.getInfo() : detail)
                .build());
    }
}
