package com.yuli.yulight.web;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

final class EditorAccounts implements UserDetailsService {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{2,31}");
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_BYTES = 72;

    private final JdbcTemplate database;
    private final PasswordEncoder passwords;

    EditorAccounts(JdbcTemplate database, PasswordEncoder passwords) {
        this.database = database;
        this.passwords = passwords;
    }

    void initialize(String username, String password) {
        if (username.isBlank() || !username.equals(username.trim())) {
            throw new IllegalStateException("编辑器启动账号必须填写可用于登录的用户名");
        }
        database.update("INSERT INTO editor_account(username) VALUES (?) ON CONFLICT (username) DO NOTHING", username);
        if (password.isBlank() || !Boolean.TRUE.equals(database.queryForObject(
                "SELECT password_hash IS NULL FROM editor_account WHERE username = ?", Boolean.class, username))) {
            return;
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new IllegalStateException("编辑器启动账号的密码不能超过 72 个 UTF-8 字节");
        }
        try {
            database.update("""
                    UPDATE editor_account SET login_key = ?, password_hash = ?
                    WHERE username = ? AND password_hash IS NULL
                    """, loginKey(username), passwords.encode(password), username);
        } catch (DuplicateKeyException conflict) {
            throw new IllegalStateException("编辑器启动账号的登录名已被其他账号使用");
        }
    }

    void register(String username, String password) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_USERNAME",
                    "用户名需为 3 至 32 位英文字母、数字、点、下划线或连字符，并以字母或数字开头");
        }
        if (password == null || password.isBlank() || password.codePointCount(0, password.length()) < MIN_PASSWORD_LENGTH
                || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD",
                    "密码至少需要 8 个字符，且不能超过 72 个 UTF-8 字节");
        }
        String key = loginKey(username);
        // 即使旧账号已经启用，也保留其所有大小写变体，供现有归属键使用。
        boolean reserved = database.queryForList(
                "SELECT username FROM editor_account WHERE legacy_owner OR login_key IS NULL", String.class)
                .stream().map(EditorAccounts::loginKey).anyMatch(key::equals);
        if (reserved || database.update("""
                INSERT INTO editor_account(username, login_key, password_hash) VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                """, username, key, passwords.encode(password)) == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_UNAVAILABLE", "用户名不可用，请选择其他用户名");
        }
    }

    /** 按登录名读取凭据，并返回用于既有数据权限检查的原始用户名。 */
    @Override
    public UserDetails loadUserByUsername(String username) {
        String key = loginKey(username);
        var candidates = database.query("""
                        SELECT username, password_hash FROM editor_account WHERE login_key = ?
                        ORDER BY (username = ?) DESC LIMIT 2
                        """,
                (row, index) -> User.withUsername(row.getString("username"))
                        .password(row.getString("password_hash")).roles("EDITOR").build(), key, username);
        if (!candidates.isEmpty()) {
            var candidate = candidates.getFirst();
            if (candidate.getUsername().equals(username)
                    || (candidates.size() == 1 && !hasOtherLegacyOwner(key, candidate.getUsername()))) {
                return candidate;
            }
        }
        throw new UsernameNotFoundException("无法确定登录账号");
    }

    private boolean hasOtherLegacyOwner(String key, String username) {
        // 计入所有历史归属键，避免账号初始化时改变别名的匹配结果。
        return database.queryForList(
                "SELECT username FROM editor_account WHERE legacy_owner AND username <> ?", String.class, username)
                .stream().map(EditorAccounts::loginKey).anyMatch(key::equals);
    }

    private static String loginKey(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
