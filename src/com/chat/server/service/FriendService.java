package com.chat.server.service;

import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Json;
import com.chat.server.dao.FriendDao;
import com.chat.server.dao.UserDao;
import com.chat.server.net.ChannelRegistry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.sql.SQLException;
import java.util.List;

/**
 * 好友搜索、申请、处理、列表与在线状态广播。
 */
public final class FriendService {

    private final FriendDao friendDao = new FriendDao();
    private final UserDao userDao = new UserDao();
    private final ChannelRegistry registry;

    public FriendService(ChannelRegistry registry) {
        this.registry = registry;
    }

    public Envelope search(long me, JsonObject data) {
        String keyword = text(data, "keyword");
        if (keyword == null || keyword.isBlank()) {
            return fail(ErrorCode.INVALID_INPUT, "请输入搜索关键词");
        }
        try {
            List<User> users = userDao.search(keyword.trim(), me, 20);
            JsonArray array = new JsonArray();
            for (User user : users) {
                JsonObject item = userJson(user);
                item.addProperty("relation", friendDao.status(me, user.id));
                array.add(item);
            }
            JsonObject payload = new JsonObject();
            payload.add("users", array);
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("搜索好友", e);
        }
    }

    public Envelope request(long me, JsonObject data) {
        Long toId = longValue(data, "toUserId");
        if (toId == null || toId == me) {
            return fail(ErrorCode.ILLEGAL_TARGET, "非法的目标用户");
        }
        synchronized (PairLocks.of(me, toId)) {
            try {
                if (userDao.findById(toId) == null) {
                    return fail(ErrorCode.NOT_FOUND, "用户不存在");
                }
                if (friendDao.exists(me, toId)) {
                    return fail(ErrorCode.ILLEGAL_TARGET, "已发送申请或已是好友");
                }
                // 对方已经先申请过，直接互相通过
                if (friendDao.status(toId, me) == 0) {
                    friendDao.accept(toId, me);
                    push(toId, me, "FRIEND_ACCEPT");
                    return ok("已成为好友", null);
                }
                friendDao.insert(me, toId, 0);
                push(toId, me, "FRIEND_REQUEST");
                return ok("申请已发送", null);
            } catch (SQLException e) {
                return dbError("发起好友申请", e);
            }
        }
    }

    public Envelope handle(long me, JsonObject data) {
        Long fromId = longValue(data, "fromUserId");
        if (fromId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少申请人");
        }
        boolean accept = data != null && data.has("accept") && data.get("accept").isJsonPrimitive()
                && data.get("accept").getAsBoolean();
        synchronized (PairLocks.of(me, fromId)) {
            try {
                if (friendDao.status(fromId, me) != 0) {
                    return fail(ErrorCode.NOT_FOUND, "没有待处理的申请");
                }
                if (accept) {
                    friendDao.accept(fromId, me);
                    push(fromId, me, "FRIEND_ACCEPT");
                    return ok("已同意", null);
                }
                friendDao.deletePair(fromId, me);
                return ok("已拒绝", null);
            } catch (SQLException e) {
                return dbError("处理好友申请", e);
            }
        }
    }

    public Envelope list(long me) {
        try {
            List<User> friends = friendDao.friends(me);
            JsonArray array = new JsonArray();
            for (User user : friends) {
                array.add(userJson(user));
            }
            JsonObject payload = new JsonObject();
            payload.add("friends", array);
            JsonArray requests = new JsonArray();
            for (User user : friendDao.incoming(me)) {
                requests.add(userJson(user));
            }
            payload.add("requests", requests);
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("拉取好友列表", e);
        }
    }

    public Envelope delete(long me, JsonObject data) {
        Long friendId = longValue(data, "friendId");
        if (friendId == null || friendId == me) {
            return fail(ErrorCode.ILLEGAL_TARGET, "非法的好友对象");
        }
        try {
            synchronized (PairLocks.of(me, friendId)) {
                if (friendDao.status(me, friendId) != 1) {
                    return fail(ErrorCode.NOT_FOUND, "对方不是你的好友");
                }
                friendDao.deletePair(me, friendId);
                JsonObject payload = new JsonObject();
                payload.addProperty("event", "FRIEND_REMOVE");
                payload.addProperty("userId", me);
                registry.push(friendId, event(payload));
                return ok("已删除好友", null);
            }
        } catch (SQLException e) {
            return dbError("删除好友", e);
        }
    }

    public void broadcastPresence(long userId, boolean online) {
        try {
            JsonObject payload = new JsonObject();
            payload.addProperty("event", "PRESENCE");
            payload.addProperty("userId", userId);
            payload.addProperty("online", online);
            Envelope event = event(payload);
            for (Long friendId : friendDao.friendIds(userId)) {
                registry.push(friendId, event);
            }
        } catch (SQLException e) {
            System.err.println("[FRIEND] 广播在线状态失败: " + e.getMessage());
        }
    }

    private void push(long targetId, long aboutUserId, String eventName) throws SQLException {
        User user = userDao.findById(aboutUserId);
        if (user == null) {
            return;
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("event", eventName);
        payload.add("user", userJson(user));
        registry.push(targetId, event(payload));
    }

    private JsonObject userJson(User user) {
        JsonObject json = new JsonObject();
        json.addProperty("id", user.id);
        json.addProperty("username", user.username);
        json.addProperty("nickname", user.nickname);
        json.addProperty("signature", user.signature);
        if (user.avatarPath != null) {
            json.addProperty("avatarPath", user.avatarPath);
        }
        json.addProperty("online", registry.isOnline(user.id));
        return json;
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
        System.err.println("[FRIEND] " + action + "失败: " + e.getMessage());
        return fail(ErrorCode.INTERNAL, "数据库错误");
    }
}
