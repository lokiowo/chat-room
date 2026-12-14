package com.chat.server.service;

import com.chat.common.model.AnonymousIdentity;
import com.chat.server.dao.AnonDao;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;

/**
 * 匿名身份分配。懒分配：成员在匿名开启后第一次发言才占用名字。
 */
public final class AnonService {

    private static final int MAX_RETRY = 20;

    private final AnonDao anonDao = new AnonDao();

    public AnonymousIdentity ensure(long groupId, long userId) throws SQLException {
        AnonymousIdentity existing = anonDao.findActive(groupId, userId);
        if (existing != null) {
            return existing;
        }
        for (int i = 0; i < MAX_RETRY; i++) {
            String name = AnonNames.randomName();
            int seed = AnonNames.randomSeed();
            try {
                long id = anonDao.insert(groupId, userId, name, seed, false);
                AnonymousIdentity identity = new AnonymousIdentity();
                identity.id = id;
                identity.groupId = groupId;
                identity.userId = userId;
                identity.anonName = name;
                identity.avatarSeed = seed;
                return identity;
            } catch (SQLIntegrityConstraintViolationException e) {
                // 名字被占用，或并发下已由另一个线程分配
                AnonymousIdentity active = anonDao.findActive(groupId, userId);
                if (active != null) {
                    return active;
                }
            }
        }
        throw new SQLException("匿名名字分配失败，请稍后重试");
    }
}
