package com.chat.server.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按群串行化：匿名开关、身份分配、群消息写入、退群转让都走同一把锁。
 */
public final class GroupLocks {

    private static final Map<Long, Object> LOCKS = new ConcurrentHashMap<>();

    private GroupLocks() {
    }

    public static Object of(long groupId) {
        return LOCKS.computeIfAbsent(groupId, key -> new Object());
    }
}
