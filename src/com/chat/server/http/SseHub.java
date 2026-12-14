package com.chat.server.http;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Json;
import com.chat.server.net.ChannelRegistry;
import com.chat.server.net.ClientChannel;
import com.chat.server.service.FriendService;
import com.chat.server.service.MessageService;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SSE 推送中心：一个浏览器标签对应一条长连接，事件格式与 TCP 信封一致。
 * 每 15 秒发一行注释心跳，防止代理断开空闲连接。
 */
public final class SseHub {

    private static final long HEARTBEAT_MS = 15_000;

    private final FriendService friendService;
    private final MessageService messageService;
    private final ChannelRegistry registry;
    private final Map<String, SseChannel> channels = new ConcurrentHashMap<>();

    public SseHub(ChannelRegistry registry, FriendService friendService, MessageService messageService) {
        this.registry = registry;
        this.friendService = friendService;
        this.messageService = messageService;
    }

    public void open(long userId, String token, HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);

        SseChannel channel = new SseChannel(exchange);
        SseChannel previous = channels.put(token, channel);
        if (previous != null) {
            previous.close();
        }
        registry.register(userId, channel);
        try {
            channel.push(ready(userId));
            messageService.deliverOffline(userId, channel);
            friendService.broadcastPresence(userId, true);
            while (!channel.isClosed()) {
                Thread.sleep(HEARTBEAT_MS);
                channel.comment("heartbeat");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | IOException e) {
            // 浏览器关闭页面或网络中断，正常收尾
        } finally {
            channels.remove(token, channel);
            channel.close();
            if (registry.unregister(userId, channel)) {
                friendService.broadcastPresence(userId, false);
            }
        }
    }

    /** 退出登录时主动断开该 token 的推送。 */
    public void close(String token) {
        if (token == null) return;
        SseChannel channel = channels.remove(token);
        if (channel != null) {
            channel.close();
        }
    }

    private Envelope ready(long userId) {
        Envelope envelope = new Envelope();
        envelope.type = MsgType.EVENT;
        envelope.ts = System.currentTimeMillis();
        envelope.data = new JsonObject();
        envelope.data.addProperty("event", "READY");
        envelope.data.addProperty("userId", userId);
        return envelope;
    }

    private static final class SseChannel implements ClientChannel {

        private final HttpExchange exchange;
        private final OutputStream out;
        private volatile boolean closed;

        private SseChannel(HttpExchange exchange) throws IOException {
            this.exchange = exchange;
            this.out = exchange.getResponseBody();
        }

        @Override
        public synchronized void push(Envelope envelope) {
            if (closed) {
                throw new IllegalStateException("SSE 已关闭");
            }
            try {
                write("data: " + Json.toJson(envelope) + "\n\n");
            } catch (IOException e) {
                close();
                throw new IllegalStateException("SSE 写入失败", e);
            }
        }

        private synchronized void comment(String text) throws IOException {
            if (!closed) {
                write(": " + text + "\n\n");
            }
        }

        private void write(String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        private boolean isClosed() {
            return closed;
        }

        private synchronized void closeInternal() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                exchange.close();
            } catch (Exception ignored) {
                // 连接已断开
            }
        }

        @Override
        public void close() {
            closeInternal();
        }
    }
}
