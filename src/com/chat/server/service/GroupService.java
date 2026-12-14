package com.chat.server.service;

import com.chat.common.model.AnonymousIdentity;
import com.chat.common.model.Group;
import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.server.dao.AnonDao;
import com.chat.server.dao.GroupDao;
import com.chat.server.dao.UserDao;
import com.chat.server.net.ChannelRegistry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.sql.SQLException;
import java.util.List;

/**
 * 群聊与群内匿名开关。
 */
public final class GroupService {

    private final GroupDao groupDao = new GroupDao();
    private final AnonDao anonDao = new AnonDao();
    private final AnonService anonService = new AnonService();
    private final UserDao userDao = new UserDao();
    private final ChannelRegistry registry;

    public GroupService(ChannelRegistry registry) {
        this.registry = registry;
    }

    public Envelope create(long userId, JsonObject data) {
        String name = text(data, "name");
        if (name == null || name.isBlank() || name.length() > 64) {
            return fail(ErrorCode.INVALID_INPUT, "群名需为 1-64 个字符");
        }
        try {
            long groupId = groupDao.create(name.trim(), userId);
            JsonObject payload = new JsonObject();
            payload.add("group", groupJson(groupDao.findById(groupId)));
            return ok("群已创建", payload);
        } catch (SQLException e) {
            return dbError("建群", e);
        }
    }

    public Envelope list(long userId) {
        try {
            JsonArray array = new JsonArray();
            for (Group group : groupDao.listForUser(userId)) {
                array.add(groupJson(group));
            }
            JsonObject payload = new JsonObject();
            payload.add("groups", array);
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("拉取群列表", e);
        }
    }

    public Envelope invite(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        Long targetId = longValue(data, "userId");
        if (groupId == null || targetId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群或用户");
        }
        synchronized (GroupLocks.of(groupId)) {
            try {
                if (!groupDao.isMember(groupId, userId)) {
                    return fail(ErrorCode.NO_PERMISSION, "你不在该群");
                }
                Group group = groupDao.findById(groupId);
                if (group == null) {
                    return fail(ErrorCode.NOT_FOUND, "群不存在");
                }
                if (userDao.findById(targetId) == null) {
                    return fail(ErrorCode.NOT_FOUND, "用户不存在");
                }
                if (groupDao.isMember(groupId, targetId)) {
                    return fail(ErrorCode.ILLEGAL_TARGET, "对方已在群里");
                }
                groupDao.addMember(groupId, targetId);

                JsonObject invitePayload = new JsonObject();
                invitePayload.addProperty("event", "GROUP_INVITE");
                invitePayload.add("group", groupJson(group));
                registry.push(targetId, event(invitePayload));

                broadcast(groupId, event(groupEvent("GROUP_MEMBER_JOIN", groupId)), targetId);
                return ok("已邀请", null);
            } catch (SQLException e) {
                return dbError("邀请入群", e);
            }
        }
    }

    public Envelope quit(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        if (groupId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群");
        }
        synchronized (GroupLocks.of(groupId)) {
            try {
                int result = groupDao.leave(groupId, userId);
                if (result < 0) {
                    return fail(ErrorCode.NOT_FOUND, "你不在该群");
                }
                if (result == 2) {
                    return ok("群已解散", null);
                }
                // 成员变动不携带真实用户 ID，避免匿名群里反查真人
                broadcast(groupId, event(groupEvent("GROUP_MEMBER_QUIT", groupId)), -1);
                return ok(result == 1 ? "已退群，群主已转让" : "已退群", null);
            } catch (SQLException e) {
                return dbError("退群", e);
            }
        }
    }

    public Envelope info(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        if (groupId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群");
        }
        try {
            Group group = groupDao.findById(groupId);
            if (group == null) {
                return fail(ErrorCode.NOT_FOUND, "群不存在");
            }
            if (!groupDao.isMember(groupId, userId)) {
                return fail(ErrorCode.NO_PERMISSION, "你不在该群");
            }
            JsonArray members = new JsonArray();
            for (Long memberId : groupDao.memberIds(groupId)) {
                User member = userDao.findById(memberId);
                if (member == null) {
                    continue;
                }
                JsonObject item = new JsonObject();
                item.addProperty("id", member.id);
                item.addProperty("nickname", member.nickname);
                if (member.avatarPath != null) {
                    item.addProperty("avatarPath", member.avatarPath);
                }
                item.addProperty("role", groupDao.roleOf(groupId, memberId));
                item.addProperty("online", registry.isOnline(memberId));
                members.add(item);
            }
            JsonObject payload = new JsonObject();
            payload.add("group", groupJson(group));
            payload.add("members", members);
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("拉取群资料", e);
        }
    }

    public Envelope dismiss(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        if (groupId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群");
        }
        synchronized (GroupLocks.of(groupId)) {
            try {
                if (!groupDao.isMember(groupId, userId)) {
                    return fail(ErrorCode.NO_PERMISSION, "你不在该群");
                }
                if (groupDao.roleOf(groupId, userId) != 2) {
                    return fail(ErrorCode.NO_PERMISSION, "只有群主可以解散");
                }
                List<Long> members = groupDao.memberIds(groupId);
                groupDao.delete(groupId);
                Envelope notice = event(groupEvent("GROUP_DISMISS", groupId));
                for (Long memberId : members) {
                    registry.push(memberId, notice);
                }
                return ok("群已解散", null);
            } catch (SQLException e) {
                return dbError("解散群", e);
            }
        }
    }

    public Envelope toggleAnon(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        boolean enabled = boolValue(data, "enabled");
        if (groupId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群");
        }
        synchronized (GroupLocks.of(groupId)) {
            try {
                if (groupDao.roleOf(groupId, userId) != 2) {
                    return fail(ErrorCode.NO_PERMISSION, "只有群主可以开关匿名");
                }
                groupDao.setAnonymousEnabled(groupId, enabled);
                if (!enabled) {
                    anonDao.revokeAll(groupId);
                }
                JsonObject payload = new JsonObject();
                payload.addProperty("event", "ANON_STATE");
                payload.addProperty("groupId", groupId);
                payload.addProperty("enabled", enabled);
                broadcast(groupId, event(payload), -1);
                return ok(enabled ? "匿名已开启" : "匿名已关闭", null);
            } catch (SQLException e) {
                return dbError("切换匿名", e);
            }
        }
    }

    public Envelope reroll(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        if (groupId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群");
        }
        synchronized (GroupLocks.of(groupId)) {
            try {
                if (!groupDao.isMember(groupId, userId)) {
                    return fail(ErrorCode.NO_PERMISSION, "你不在该群");
                }
                Group group = groupDao.findById(groupId);
                if (group == null) {
                    return fail(ErrorCode.NOT_FOUND, "群不存在");
                }
                if (!group.anonymousEnabled) {
                    return fail(ErrorCode.INVALID_INPUT, "该群未开启匿名");
                }
                AnonymousIdentity identity = anonDao.findActive(groupId, userId);
                if (identity == null) {
                    identity = anonService.ensure(groupId, userId);
                } else if (identity.rerollUsed) {
                    return fail(ErrorCode.ANON_LIMIT, "本场只能换一次身份");
                } else {
                    anonDao.revoke(identity.id);
                    identity = anonService.ensure(groupId, userId);
                }
                anonDao.markRerolled(identity.id);
                JsonObject payload = new JsonObject();
                payload.addProperty("anonName", identity.anonName);
                payload.addProperty("avatarSeed", identity.avatarSeed);
                return ok("已更换身份", payload);
            } catch (SQLException e) {
                return dbError("更换匿名身份", e);
            }
        }
    }

    private void broadcast(long groupId, Envelope envelope, long exceptUserId) {
        try {
            for (Long memberId : groupDao.memberIds(groupId)) {
                if (memberId == exceptUserId) {
                    continue;
                }
                registry.push(memberId, envelope);
            }
        } catch (SQLException e) {
            System.err.println("[GROUP] 广播失败: " + e.getMessage());
        }
    }

    private JsonObject groupJson(Group group) {
        JsonObject json = new JsonObject();
        json.addProperty("id", group.id);
        json.addProperty("name", group.name);
        json.addProperty("ownerId", group.ownerId);
        json.addProperty("anonymousEnabled", group.anonymousEnabled);
        return json;
    }

    private JsonObject groupEvent(String name, long groupId) {
        JsonObject payload = new JsonObject();
        payload.addProperty("event", name);
        payload.addProperty("groupId", groupId);
        return payload;
    }

    private Envelope event(JsonObject payload) {
        Envelope env = new Envelope();
        env.type = MsgType.EVENT;
        env.ts = System.currentTimeMillis();
        env.data = payload;
        return env;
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

    private Long longValue(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return null;
        }
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        try {
            return element.getAsLong();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean boolValue(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return false;
        }
        JsonElement element = data.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsBoolean();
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

    private Envelope dbError(String action, SQLException e) {
        System.err.println("[GROUP] " + action + "失败: " + e.getMessage());
        return fail(ErrorCode.INTERNAL, "数据库错误");
    }
}
