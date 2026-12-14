package com.chat.server.net;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.Frame;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Json;
import com.chat.server.game.GameService;
import com.chat.server.media.MediaStore;
import com.chat.server.service.AuthService;
import com.chat.server.service.FriendService;
import com.chat.server.service.GroupService;
import com.chat.server.service.MessageService;
import com.chat.server.service.ProfileService;
import com.chat.server.voice.CallService;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 桌面端 TCP 入口。连接读取超时 120 秒，客户端需每 30 秒发一次 PING。
 * 媒体上传走三段式：MEDIA_BEGIN → 若干 0x02 二进制帧 → MEDIA_END。
 */
public final class TcpServer {

    private static final int CORE_POOL_SIZE = 8;
    private static final int MAX_POOL_SIZE = 100;
    private static final int QUEUE_CAPACITY = 32;
    private static final int READ_TIMEOUT_MS = 120_000;

    private final ServerSocket serverSocket;
    private final ThreadPoolExecutor pool;
    private final AuthService authService;
    private final FriendService friendService;
    private final MessageService messageService;
    private final GroupService groupService;
    private final ChannelRegistry registry;
    private final MediaStore mediaStore;
    private final GameService gameService;
    private final CallService callService;
    private final ProfileService profileService;

    public TcpServer(int port, AuthService authService, FriendService friendService,
                     MessageService messageService, GroupService groupService,
                     ChannelRegistry registry, MediaStore mediaStore, GameService gameService,
                     CallService callService, ProfileService profileService) throws IOException {
        this.serverSocket = new ServerSocket(port);
        this.authService = authService;
        this.friendService = friendService;
        this.messageService = messageService;
        this.groupService = groupService;
        this.registry = registry;
        this.mediaStore = mediaStore;
        this.gameService = gameService;
        this.callService = callService;
        this.profileService = profileService;
        this.pool = new ThreadPoolExecutor(
                CORE_POOL_SIZE, MAX_POOL_SIZE, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public void start() {
        Thread thread = new Thread(this::acceptLoop, "tcp-accept");
        thread.start();
        System.out.println("[TCP] 监听 " + serverSocket.getLocalPort());
    }

    public void stop() {
        closeQuietly(serverSocket);
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!Thread.currentThread().isInterrupted() && !serverSocket.isClosed()) {
            Socket socket;
            try {
                socket = serverSocket.accept();
                socket.setSoTimeout(READ_TIMEOUT_MS);
            } catch (IOException e) {
                if (!serverSocket.isClosed()) {
                    System.err.println("[TCP] 接受连接失败: " + e.getMessage());
                }
                return;
            }
            try {
                pool.execute(() -> handle(socket));
            } catch (RejectedExecutionException e) {
                System.err.println("[TCP] 连接数已满，拒绝 " + socket.getRemoteSocketAddress());
                closeQuietly(socket);
            }
        }
    }

    private void handle(Socket socket) {
        String remote = String.valueOf(socket.getRemoteSocketAddress());
        TcpChannel channel = new TcpChannel(socket);
        Long userId = null;
        String token = null;
        MediaStore.Upload upload = null;
        try (Socket client = socket) {
            Frame frame;
            while ((frame = Frame.readFrom(client.getInputStream())) != null) {
                if (frame.getType() == Frame.TYPE_BINARY) {
                    // BEGIN 之后的二进制帧都属于同一次上传，不需要再做归属判断
                    if (upload == null) {
                        channel.push(fail(ErrorCode.MEDIA_LIMIT, "没有进行中的上传"));
                        continue;
                    }
                    try {
                        mediaStore.append(upload, frame.getPayload());
                    } catch (MediaStore.MediaException e) {
                        mediaStore.abort(upload);
                        upload = null;
                        channel.push(fail(ErrorCode.MEDIA_LIMIT, e.getMessage()));
                    }
                    continue;
                }
                Envelope in;
                try {
                    in = Json.fromJson(frame.text(), Envelope.class);
                } catch (RuntimeException e) {
                    channel.push(error("帧内容不是合法 JSON"));
                    continue;
                }
                if (in == null || in.type == null) {
                    channel.push(error("信封缺少 type"));
                    continue;
                }

                if (MsgType.PING.equals(in.type)) {
                    Envelope out = new Envelope();
                    out.type = MsgType.PONG;
                    out.ts = System.currentTimeMillis();
                    out.code = ErrorCode.OK;
                    out.id = in.id;
                    channel.push(out);
                    continue;
                }

                if (MsgType.REGISTER.equals(in.type)) {
                    Envelope out = authService.register(in.data);
                    out.id = in.id;
                    channel.push(out);
                    continue;
                }

                if (MsgType.LOGIN.equals(in.type)) {
                    Envelope out = authService.login(in.data,
                            client.getInetAddress().getHostAddress(), "desktop");
                    out.id = in.id;
                    channel.push(out);
                    if (out.code == ErrorCode.OK && out.data != null && out.data.has("token")) {
                        token = out.data.get("token").getAsString();
                        userId = out.data.get("userId").getAsLong();
                        registry.register(userId, channel);
                        messageService.deliverOffline(userId, channel);
                        friendService.broadcastPresence(userId, true);
                    }
                    continue;
                }

                if (userId == null) {
                    Envelope out = new Envelope();
                    out.type = MsgType.ERROR;
                    out.ts = System.currentTimeMillis();
                    out.code = ErrorCode.UNAUTHORIZED;
                    out.msg = "请先登录";
                    out.id = in.id;
                    channel.push(out);
                    continue;
                }

                Envelope out;
                if (MsgType.LOGOUT.equals(in.type)) {
                    out = authService.logout(token);
                    out.id = in.id;
                    channel.push(out);
                    if (registry.unregister(userId, channel)) {
                        friendService.broadcastPresence(userId, false);
                    }
                    userId = null;
                    token = null;
                    continue;
                } else if (MsgType.MEDIA_BEGIN.equals(in.type)) {
                    // 同一连接同时只允许一个上传，新的 BEGIN 会丢弃旧的临时文件
                    if (upload != null) {
                        mediaStore.abort(upload);
                        upload = null;
                    }
                    String name = text(in.data, "name");
                    String mime = text(in.data, "mime");
                    Long size = longValue(in.data, "size");
                    if (size == null) {
                        out = fail(ErrorCode.MEDIA_LIMIT, "缺少文件大小");
                    } else {
                        try {
                            upload = mediaStore.begin(userId, name, mime, size);
                            JsonObject payload = new JsonObject();
                            payload.addProperty("uploadId", upload.id);
                            out = ok("开始上传", payload);
                        } catch (MediaStore.MediaException e) {
                            out = fail(ErrorCode.MEDIA_LIMIT, e.getMessage());
                        }
                    }
                } else if (MsgType.MEDIA_END.equals(in.type)) {
                    out = handleMediaEnd(upload, in.data);
                    upload = null;
                } else if (MsgType.FRIEND_SEARCH.equals(in.type)) {
                    out = friendService.search(userId, in.data);
                } else if (MsgType.FRIEND_REQUEST.equals(in.type)) {
                    out = friendService.request(userId, in.data);
                } else if (MsgType.FRIEND_HANDLE.equals(in.type)) {
                    out = friendService.handle(userId, in.data);
                } else if (MsgType.FRIEND_LIST.equals(in.type)) {
                    out = friendService.list(userId);
                } else if (MsgType.FRIEND_DELETE.equals(in.type)) {
                    out = friendService.delete(userId, in.data);
                } else if (MsgType.PROFILE_UPDATE.equals(in.type)) {
                    out = profileService.update(userId, in.data);
                } else if (MsgType.CHAT_SEND.equals(in.type)) {
                    out = messageService.send(userId, in.data);
                } else if (MsgType.CHAT_HISTORY.equals(in.type)) {
                    out = messageService.history(userId, in.data);
                } else if (MsgType.CHAT_READ.equals(in.type)) {
                    out = messageService.read(userId, in.data);
                } else if (MsgType.CHAT_RECALL.equals(in.type)) {
                    out = messageService.recall(userId, in.data);
                } else if (MsgType.CHAT_FORWARD.equals(in.type)) {
                    out = messageService.forward(userId, in.data);
                } else if (MsgType.CONV_LIST.equals(in.type)) {
                    out = messageService.conversations(userId);
                } else if (MsgType.GROUP_CREATE.equals(in.type)) {
                    out = groupService.create(userId, in.data);
                } else if (MsgType.GROUP_LIST.equals(in.type)) {
                    out = groupService.list(userId);
                } else if (MsgType.GROUP_INFO.equals(in.type)) {
                    out = groupService.info(userId, in.data);
                } else if (MsgType.GROUP_INVITE.equals(in.type)) {
                    out = groupService.invite(userId, in.data);
                } else if (MsgType.GROUP_QUIT.equals(in.type)) {
                    out = groupService.quit(userId, in.data);
                } else if (MsgType.GROUP_DISMISS.equals(in.type)) {
                    out = groupService.dismiss(userId, in.data);
                } else if (MsgType.ANON_TOGGLE.equals(in.type)) {
                    out = groupService.toggleAnon(userId, in.data);
                } else if (MsgType.ANON_REROLL.equals(in.type)) {
                    out = groupService.reroll(userId, in.data);
                } else if (MsgType.GAME_INVITE.equals(in.type)) {
                    out = gameService.invite(userId, in.data);
                } else if (MsgType.GAME_ACCEPT.equals(in.type)) {
                    out = gameService.accept(userId, in.data);
                } else if (MsgType.GAME_DECLINE.equals(in.type)) {
                    out = gameService.decline(userId, in.data);
                } else if (MsgType.GAME_MOVE.equals(in.type)) {
                    out = gameService.move(userId, in.data);
                } else if (MsgType.GAME_RESIGN.equals(in.type)) {
                    out = gameService.resign(userId, in.data);
                } else if (MsgType.GAME_STATE.equals(in.type)) {
                    out = gameService.state(userId, in.data);
                } else if (MsgType.GAME_PENDING.equals(in.type)) {
                    out = gameService.pending(userId, in.data);
                } else if (MsgType.CALL_INVITE.equals(in.type)) {
                    out = callService.invite(userId, client.getInetAddress(), in.data);
                } else if (MsgType.CALL_ACCEPT.equals(in.type)) {
                    out = callService.accept(userId, client.getInetAddress(), in.data);
                } else if (MsgType.CALL_HANGUP.equals(in.type)) {
                    out = callService.hangup(userId, in.data);
                } else {
                    out = error("不支持的消息类型: " + in.type);
                }
                out.id = in.id;
                channel.push(out);
            }
        } catch (SocketTimeoutException e) {
            System.err.println("[TCP] " + remote + " 读超时，断开");
        } catch (Exception e) {
            System.err.println("[TCP] " + remote + " 连接异常: " + e.getMessage());
        } finally {
            if (upload != null) {
                mediaStore.abort(upload);
            }
            if (userId != null) {
                // 只有当前注册的通道被移除，才说明用户真的下线
                if (registry.unregister(userId, channel)) {
                    friendService.broadcastPresence(userId, false);
                }
                authService.logout(token);
            }
        }
    }

    private Envelope handleMediaEnd(MediaStore.Upload upload, JsonObject data) {
        String uploadId = text(data, "uploadId");
        if (upload == null || uploadId == null || !uploadId.equals(upload.id)) {
            mediaStore.abort(upload);
            return fail(ErrorCode.MEDIA_LIMIT, "没有匹配的上传");
        }
        try {
            String path = mediaStore.finish(upload);
            JsonObject payload = new JsonObject();
            payload.addProperty("path", path);
            payload.addProperty("size", upload.declared);
            return ok("上传完成", payload);
        } catch (MediaStore.MediaException e) {
            return fail(ErrorCode.MEDIA_LIMIT, e.getMessage());
        }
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
        Envelope out = new Envelope();
        out.type = MsgType.ACK;
        out.ts = System.currentTimeMillis();
        out.code = ErrorCode.OK;
        out.msg = message;
        out.data = payload;
        return out;
    }

    private Envelope fail(int code, String message) {
        Envelope out = new Envelope();
        out.type = MsgType.ACK;
        out.ts = System.currentTimeMillis();
        out.code = code;
        out.msg = message;
        return out;
    }

    private Envelope error(String message) {
        Envelope out = new Envelope();
        out.type = MsgType.ERROR;
        out.ts = System.currentTimeMillis();
        out.code = ErrorCode.INTERNAL;
        out.msg = message;
        return out;
    }

    private void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // 关闭失败不影响进程退出
        }
    }
}
