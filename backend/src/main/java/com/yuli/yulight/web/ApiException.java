package com.yuli.yulight.web;

import org.springframework.http.HttpStatus;

import java.util.Map;

/** 表示需要通过 HTTP 返回给调用方的业务错误。 */
public final class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    /** 创建带有稳定错误码的业务错误。 */
    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    /** 创建可携带当前修订号等安全信息的业务错误。 */
    public ApiException(HttpStatus status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = Map.copyOf(details);
    }

    /** 返回应使用的 HTTP 状态。 */
    public HttpStatus status() { return status; }

    /** 返回供界面判断的稳定错误码。 */
    public String code() { return code; }

    /** 返回可对调用方披露的结构化错误详情。 */
    public Map<String, Object> details() { return details; }
}
