package com.chat.server.net;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.MsgType;
import com.google.gson.JsonObject;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 在线用户通道表。一个用户同一时刻只保留最新登录的连接，
 * 被替换的通道会收到 KICKED 事件并关闭，避免旧窗口静默收发。
 */
public final class ChannelRegistry {

    private final Map<Long, ClientChannel> channels = new ConcurrentHashMap<>();

    public void register(long userId, ClientChannel channel) {
        ClientChannel previous = channels.put(userId, channel);
        if (previous != null && previous != channel) {
            try {
                previous.push(kicked());
            } catch (RuntimeException ignored) {
                // 旧通道已经断开
            }
            try {
                previous.close();
            } catch (Exception ignored) {
                // 关闭失败不影响新通道
            }
        }
    }

    /** 返回是否真的移除了当前通道；旧连接不能影响新连接注册的通道。 */
    public boolean unregister(long userId, ClientChannel channel) {
        return channels.remove(userId, channel);
    }

    public boolean isOnline(long userId) {
        return channels.containsKey(userId);
    }

    public boolean push(long userId, Envelope envelope) {
        ClientChannel channel = channels.get(userId);
        if (channel == null) {
            return false;
        }
        try {
            channel.push(envelope);
            return true;
        } catch (RuntimeException e) {
            channels.remove(userId, channel);
            return false;
        }
    }

    private Envelope kicked() {
        JsonObject data = new JsonObject();
        data.addProperty("event", "KICKED");
        data.addProperty("reason", "账号已在其他设备登录");
        Envelope envelope = new Envelope();
        envelope.type = MsgType.EVENT;
        envelope.ts = System.currentTimeMillis();
        envelope.data = data;
        return envelope;
    }
}
