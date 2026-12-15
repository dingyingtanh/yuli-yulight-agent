package com.yuli.yulight.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;
import java.util.UUID;

@RestControllerAdvice
final class ApiErrorHandler {

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorBody> businessError(ApiException exception) {
        return ResponseEntity.status(exception.status()).body(body(exception.code(), exception.getMessage(), exception.details()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorBody> invalidRequest() {
        return ResponseEntity.badRequest().body(body("BAD_REQUEST", "请求内容格式不正确", Map.of()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorBody> oversizedFile() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(body("FILE_TOO_LARGE", "图片超过上传大小限制", Map.of()));
    }

    @ExceptionHandler(DataAccessResourceFailureException.class)
    ResponseEntity<ErrorBody> databaseUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(body("SERVICE_UNAVAILABLE", "数据服务暂时不可用，请稍后重试", Map.of()));
    }

    static ErrorBody body(String code, String message, Map<String, Object> details) {
        return new ErrorBody(code, message, UUID.randomUUID().toString(), details);
    }

    record ErrorBody(String code, String message, String traceId, Map<String, Object> details) { }
}
