package com.chat.server.security;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存会话表：token -> 用户与过期时间。
 * 服务重启后全部失效；每创建 64 个会话顺带清理一批过期条目。
 */
public final class SessionManager {

    private static final long TTL_MS = 7L * 24 * 60 * 60 * 1000;
    private static final long SWEEP_INTERVAL = 64;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Entry> sessions = new ConcurrentHashMap<>();
    private final AtomicLong created = new AtomicLong();

    public String create(long userId) {
        if (created.incrementAndGet() % SWEEP_INTERVAL == 0) {
            sweepExpired();
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.put(token, new Entry(userId, System.currentTimeMillis() + TTL_MS));
        return token;
    }

    public Long userId(String token) {
        if (token == null) {
            return null;
        }
        Entry entry = sessions.get(token);
        if (entry == null) {
            return null;
        }
        if (entry.expireAt < System.currentTimeMillis()) {
            sessions.remove(token);
            return null;
        }
        return entry.userId;
    }

    public void remove(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    private void sweepExpired() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(entry -> entry.getValue().expireAt < now);
    }

    private record Entry(long userId, long expireAt) {
    }
}
