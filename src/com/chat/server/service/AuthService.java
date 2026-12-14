package com.chat.server.service;

import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.server.dao.UserDao;
import com.chat.server.security.LoginLimiter;
import com.chat.server.security.PasswordHasher;
import com.chat.server.security.SessionManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;

/**
 * 注册、登录、登出。TCP 与 HTTP 两个入口共用。
 */
public final class AuthService {

    private static final String USERNAME_PATTERN = "[A-Za-z0-9_]{3,20}";

    private final UserDao userDao = new UserDao();
    private final SessionManager sessions = new SessionManager();
    private final LoginLimiter limiter = new LoginLimiter();

    public Envelope register(JsonObject data) {
        String username = text(data, "username");
        String password = text(data, "password");
        String nickname = text(data, "nickname");

        if (username == null || !username.matches(USERNAME_PATTERN)) {
            return fail(ErrorCode.INVALID_INPUT, "用户名需为 3-20 位字母、数字或下划线");
        }
        if (password == null || password.length() < 6 || password.length() > 64) {
            return fail(ErrorCode.INVALID_INPUT, "密码长度需为 6-64 位");
        }
        if (nickname == null || nickname.isBlank()) {
            nickname = username;
        }
        if (nickname.length() > 32) {
            return fail(ErrorCode.INVALID_INPUT, "昵称不能超过 32 个字符");
        }

        try {
            if (userDao.findByUsername(username) != null) {
                return fail(ErrorCode.USERNAME_TAKEN, "用户名已存在");
            }
            String salt = PasswordHasher.newSalt();
            long userId = userDao.insert(username, PasswordHasher.hash(salt, password), salt, nickname);

            JsonObject payload = new JsonObject();
            payload.addProperty("userId", userId);
            payload.addProperty("username", username);
            payload.addProperty("nickname", nickname);
            return ok("注册成功", payload);
        } catch (SQLIntegrityConstraintViolationException e) {
            // 查重与插入之间的并发竞争，由唯一索引兜底
            return fail(ErrorCode.USERNAME_TAKEN, "用户名已存在");
        } catch (SQLException e) {
            System.err.println("[AUTH] 注册失败: " + e.getMessage());
            return fail(ErrorCode.INTERNAL, "数据库错误");
        }
    }

    public Envelope login(JsonObject data, String ip, String client) {
        String username = text(data, "username");
        String password = text(data, "password");
        if (username == null || password == null) {
            return fail(ErrorCode.INVALID_INPUT, "用户名和密码不能为空");
        }
        if (limiter.isBlocked(username, ip)) {
            return fail(ErrorCode.RATE_LIMITED, "登录失败次数过多，请 10 分钟后再试");
        }

        try {
            User user = userDao.findByUsername(username);
            if (user == null || !PasswordHasher.verify(user.salt, password, user.passwordHash)) {
                limiter.recordFailure(username, ip);
                if (user != null) {
                    userDao.recordLogin(user.id, ip, client, false);
                }
                return fail(ErrorCode.BAD_CREDENTIALS, "用户名或密码错误");
            }

            limiter.clearAccount(username);
            userDao.updateLastLogin(user.id);
            userDao.recordLogin(user.id, ip, client, true);
            String token = sessions.create(user.id);

            JsonObject payload = new JsonObject();
            payload.addProperty("token", token);
            payload.addProperty("userId", user.id);
            payload.addProperty("username", user.username);
            payload.addProperty("nickname", user.nickname);
            return ok("登录成功", payload);
        } catch (SQLException e) {
            System.err.println("[AUTH] 登录失败: " + e.getMessage());
            return fail(ErrorCode.INTERNAL, "数据库错误");
        }
    }

    public Envelope logout(String token) {
        Long userId = sessions.userId(token);
        sessions.remove(token);
        if (userId != null) {
            try {
                userDao.updateStatus(userId, 0);
            } catch (SQLException e) {
                System.err.println("[AUTH] 更新离线状态失败: " + e.getMessage());
            }
        }
        return ok("已退出", null);
    }

    public Long userIdOf(String token) {
        return sessions.userId(token);
    }

    private String text(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return null;
        }
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        return element.getAsString();
    }

    private Envelope ok(String message, JsonObject payload) {
        Envelope env = new Envelope();
        env.type = MsgType.ACK;
        env.ts = System.currentTimeMillis();
        env.code = ErrorCode.OK;
        env.msg = message;
        env.data = payload;
        return env;
    }

    private Envelope fail(int code, String message) {
        Envelope env = new Envelope();
        env.type = MsgType.ACK;
        env.ts = System.currentTimeMillis();
        env.code = code;
        env.msg = message;
        return env;
    }
}
