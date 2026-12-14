package com.chat.server.service;

/**
 * 好友对级串行锁：发消息与删好友必须互斥，避免删除完成后仍插入一条“看不见”的消息。
 * 使用固定分段锁，内存占用恒定；不同对偶发碰撞只会短暂排队。
 */
public final class PairLocks {

    private static final Object[] LOCKS = new Object[64];

    static {
        for (int i = 0; i < LOCKS.length; i++) {
            LOCKS[i] = new Object();
        }
    }

    private PairLocks() {
    }

    public static Object of(long a, long b) {
        long min = Math.min(a, b);
        long max = Math.max(a, b);
        int index = (int) Math.floorMod(min * 31 + max, LOCKS.length);
        return LOCKS[index];
    }
}
