package com.yuli.yulight.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 提供工作室注册状态和自助注册接口。 */
@RestController
@RequestMapping("/api/v1/auth")
final class RegistrationController {

    private final EditorAccounts accounts;
    private final boolean registrationEnabled;

    RegistrationController(EditorAccounts accounts,
                           @Value("${yulight.auth.registration-enabled}") boolean registrationEnabled) {
        this.accounts = accounts;
        this.registrationEnabled = registrationEnabled;
    }

    /** 返回此部署是否接受自助注册，供登录页决定是否显示注册入口。 */
    @GetMapping("/options")
    Map<String, Boolean> options() {
        return Map.of("registrationEnabled", registrationEnabled);
    }

    /** 校验用户名和密码并保存账号。需要 CSRF 令牌，创建成功返回 201。 */
    @PostMapping(path = "/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    void register(@RequestBody RegistrationRequest request) {
        if (!registrationEnabled) {
            throw new ApiException(HttpStatus.FORBIDDEN, "REGISTRATION_DISABLED", "当前未开放注册");
        }
        accounts.register(request.username(), request.password());
    }

    record RegistrationRequest(String username, String password) {
        /** 在调试日志中隐藏注册密码。 */
        @Override
        public String toString() {
            return "RegistrationRequest";
        }
    }
}
