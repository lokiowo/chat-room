package com.chat.server.voice;

import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.server.dao.FriendDao;
import com.chat.server.dao.UserDao;
import com.chat.server.net.ChannelRegistry;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 语音通话信令：呼叫、接听、挂断。
 * 音频不经过这里，接听后两端地址登记到 VoiceRelay，由 UDP 中继转发。
 */
public final class CallService {

    private static final long INVITE_TTL_MS = 60_000;

    private final FriendDao friendDao = new FriendDao();
    private final UserDao userDao = new UserDao();
    private final ChannelRegistry registry;
    private final VoiceRelay relay;
    private final Map<Long, Call> calls = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong(System.currentTimeMillis() % 1_000_000);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "call-timer");
        thread.setDaemon(true);
        return thread;
    });

    public CallService(ChannelRegistry registry, VoiceRelay relay) {
        this.registry = registry;
        this.relay = relay;
        timer.scheduleAtFixedRate(this::sweep, 5, 5, TimeUnit.SECONDS);
    }

    public Envelope invite(long userId, InetAddress ip, JsonObject data) {
        Long toId = longValue(data, "toUserId");
        Integer udpPort = intValue(data, "udpPort");
        if (toId == null || toId == userId) {
            return fail(ErrorCode.ILLEGAL_TARGET, "非法呼叫对象");
        }
        if (!validPort(udpPort)) {
            return fail(ErrorCode.INVALID_INPUT, "语音端口不合法");
        }
        try {
            if (friendDao.status(userId, toId) != 1) {
                return fail(ErrorCode.NO_PERMISSION, "只能呼叫好友");
            }
            if (!registry.isOnline(toId)) {
                return fail(ErrorCode.NOT_FOUND, "对方不在线");
            }
            long callId = ids.incrementAndGet();
            Call call = new Call(callId, userId, toId, new InetSocketAddress(ip, udpPort));
            calls.put(callId, call);

            JsonObject payload = new JsonObject();
            payload.addProperty("callId", callId);
            payload.addProperty("fromUserId", userId);
            payload.addProperty("fromName", name(userId));
            registry.push(toId, event("CALL_INVITE", payload));

            JsonObject ack = new JsonObject();
            ack.addProperty("callId", callId);
            return ok("正在呼叫", ack);
        } catch (SQLException e) {
            return dbError("发起通话", e);
        }
    }

    public Envelope accept(long userId, InetAddress ip, JsonObject data) {
        Long callId = longValue(data, "callId");
        Integer udpPort = intValue(data, "udpPort");
        Call call = callId == null ? null : calls.get(callId);
        if (call == null) {
            return fail(ErrorCode.NOT_FOUND, "通话不存在或已结束");
        }
        if (!validPort(udpPort)) {
            return fail(ErrorCode.INVALID_INPUT, "语音端口不合法");
        }
        synchronized (call) {
            if (userId != call.calleeId) {
                return fail(ErrorCode.NO_PERMISSION, "只有被叫方能接听");
            }
            if (call.active) {
                return fail(ErrorCode.INVALID_INPUT, "通话已开始");
            }
            call.calleeAddr = new InetSocketAddress(ip, udpPort);
            call.active = true;
            call.createdAt = System.currentTimeMillis();
            relay.register(call.id, call.callerAddr, call.calleeAddr);

            JsonObject payload = new JsonObject();
            payload.addProperty("callId", call.id);
            payload.addProperty("callerId", call.callerId);
            payload.addProperty("calleeId", call.calleeId);
            payload.addProperty("callerName", name(call.callerId));
            payload.addProperty("calleeName", name(call.calleeId));
            broadcast(call, event("CALL_ACCEPTED", payload));
            return ok("通话已接通", payload);
        }
    }

    public Envelope hangup(long userId, JsonObject data) {
        Long callId = longValue(data, "callId");
        Call call = callId == null ? null : calls.get(callId);
        if (call == null) {
            return fail(ErrorCode.NOT_FOUND, "通话不存在或已结束");
        }
        synchronized (call) {
            if (userId != call.callerId && userId != call.calleeId) {
                return fail(ErrorCode.NO_PERMISSION, "你不在该通话中");
            }
            calls.remove(call.id);
            relay.remove(call.id);
            JsonObject payload = new JsonObject();
            payload.addProperty("callId", call.id);
            payload.addProperty("userId", userId);
            payload.addProperty("reason", call.active ? "hangup" : "declined");
            long other = userId == call.callerId ? call.calleeId : call.callerId;
            registry.push(other, event("CALL_END", payload));
            return ok("已挂断", null);
        }
    }

    private void sweep() {
        long now = System.currentTimeMillis();
        for (Call call : new ArrayList<>(calls.values())) {
            synchronized (call) {
                if (call.active || now - call.createdAt <= INVITE_TTL_MS) {
                    continue;
                }
                if (calls.remove(call.id) == null) {
                    continue;
                }
                relay.remove(call.id);
                JsonObject payload = new JsonObject();
                payload.addProperty("callId", call.id);
                payload.addProperty("userId", 0L);
                payload.addProperty("reason", "timeout");
                registry.push(call.callerId, event("CALL_END", payload));
            }
        }
    }

    private void broadcast(Call call, Envelope envelope) {
        registry.push(call.callerId, envelope);
        registry.push(call.calleeId, envelope);
    }

    private String name(long userId) {
        try {
            User user = userDao.findById(userId);
            return user == null ? "好友" : user.nickname;
        } catch (SQLException e) {
            return "好友";
        }
    }

    private static boolean validPort(Integer port) {
        return port != null && port >= 1024 && port <= 65535;
    }

    private Envelope event(String name, JsonObject payload) {
        payload.addProperty("event", name);
        Envelope envelope = new Envelope();
        envelope.type = MsgType.EVENT;
        envelope.ts = System.currentTimeMillis();
        envelope.data = payload;
        return envelope;
    }

    private Integer intValue(JsonObject data, String key) {
        Long value = longValue(data, key);
        if (value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            return null;
        }
        return value.intValue();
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
        Envelope envelope = new Envelope();
        envelope.type = MsgType.ACK;
        envelope.ts = System.currentTimeMillis();
        envelope.code = ErrorCode.OK;
        envelope.msg = message;
        envelope.data = payload;
        return envelope;
    }

    private Envelope fail(int code, String message) {
        Envelope envelope = new Envelope();
        envelope.type = MsgType.ACK;
        envelope.ts = System.currentTimeMillis();
        envelope.code = code;
        envelope.msg = message;
        return envelope;
    }

    private Envelope dbError(String action, SQLException e) {
        System.err.println("[CALL] " + action + "失败: " + e.getMessage());
        return fail(ErrorCode.INTERNAL, "数据库错误");
    }

    private static final class Call {
        private final long id;
        private final long callerId;
        private final long calleeId;
        private final InetSocketAddress callerAddr;
        private InetSocketAddress calleeAddr;
        private boolean active;
        private long createdAt = System.currentTimeMillis();

        private Call(long id, long callerId, long calleeId, InetSocketAddress callerAddr) {
            this.id = id;
            this.callerId = callerId;
            this.calleeId = calleeId;
            this.callerAddr = callerAddr;
        }
    }
}
