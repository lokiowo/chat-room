package com.chat.server.security;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 分层限流：账号 5 分钟内失败 5 次锁账号，IP 5 分钟内失败 20 次锁 IP。
 * 账号维度优先，避免同一出口 IP 下其他人被误伤。
 */
public final class LoginLimiter {

    private static final int ACCOUNT_MAX_FAILURES = 5;
    private static final int IP_MAX_FAILURES = 20;
    private static final long WINDOW_MS = 5L * 60 * 1000;
    private static final long BLOCK_MS = 10L * 60 * 1000;

    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();
    private final Map<String, Long> blockedUntil = new ConcurrentHashMap<>();

    public boolean isBlocked(String username, String ip) {
        return blocked("u:" + username) || blocked("ip:" + ip);
    }

    public void recordFailure(String username, String ip) {
        bump("u:" + username, ACCOUNT_MAX_FAILURES);
        bump("ip:" + ip, IP_MAX_FAILURES);
    }

    /** 登录成功后只清账号计数，避免用自己账号重置整个 IP 的记录。 */
    public void clearAccount(String username) {
        String key = "u:" + username;
        failures.remove(key);
        blockedUntil.remove(key);
    }

    private boolean blocked(String key) {
        Long until = blockedUntil.get(key);
        if (until == null) {
            return false;
        }
        if (until > System.currentTimeMillis()) {
            return true;
        }
        // 条件删除，避免删掉其他线程刚写入的新锁定
        blockedUntil.remove(key, until);
        return false;
    }

    private void bump(String key, int maxFailures) {
        long now = System.currentTimeMillis();
        Deque<Long> queue = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (queue) {
            while (!queue.isEmpty() && now - queue.peekFirst() > WINDOW_MS) {
                queue.pollFirst();
            }
            queue.addLast(now);
            if (queue.size() >= maxFailures) {
                blockedUntil.put(key, now + BLOCK_MS);
                queue.clear();
            }
        }
    }
}
