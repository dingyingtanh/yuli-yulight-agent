package com.yuli.yulight.web;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Map;

/** 提供编辑器的健康状态和客户端会话信息。 */
@RestController
@RequestMapping("/api/v1")
public class SessionController {

    private final JdbcTemplate database;

    SessionController(JdbcTemplate database) {
        this.database = database;
    }

    /** 返回 Web 服务存活状态。 */
    @GetMapping("/health")
    public Map<String, String> health() {
        database.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "ok");
    }

    /** 获取当前浏览器会话的写请求校验令牌，包括登录表单。 */
    @GetMapping("/auth/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    /** 获取当前登录用户名。 */
    @GetMapping("/auth/session")
    public Map<String, String> session(Principal principal) {
        return Map.of("username", principal.getName());
    }
}
