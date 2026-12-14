package com.chat.client.core;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Config;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 长连接客户端：后台线程读帧，请求按 id 匹配，主动推送交给事件回调。
 * 每 30 秒发心跳；连接意外断开后用保存的账号密码自动重连并触发重连回调。
 * 每次连接绑定独立的流对象，旧读线程不会读到新连接的数据。
 * 媒体上传走三段式，下载走 HTTP（与网页端同一条链路）。
 */
public final class ChatClient implements Closeable {

    private static final int CHUNK_BYTES = 60 * 1024;
    private static final int MAX_RECONNECT_ATTEMPTS = 8;

    private final String host;
    private final int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, CompletableFuture<Envelope>> pending = new ConcurrentHashMap<>();
    private final ExecutorService reader = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "chat-reader");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "chat-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean reconnecting = new AtomicBoolean();
    private final Object linkLock = new Object();

    private volatile Link link;
    private volatile Consumer<Envelope> eventHandler = envelope -> {
    };
    private volatile Runnable reconnectHandler = () -> {
    };
    private volatile String token;
    private volatile String username;
    private volatile String password;
    private volatile boolean closed;

    public ChatClient() throws IOException {
        this(Config.get("server.host", "127.0.0.1"), Config.getInt("tcp.port", 9000));
    }

    public ChatClient(String host, int port) throws IOException {
        this.host = host;
        this.port = port;
        this.link = openLink();
    }

    public void start() {
        Link current = link;
        reader.submit(() -> readLoop(current));
        heartbeat.scheduleAtFixedRate(this::sendHeartbeat, 30, 30, TimeUnit.SECONDS);
    }

    public void setEventHandler(Consumer<Envelope> handler) {
        this.eventHandler = handler;
    }

    public void setReconnectHandler(Runnable handler) {
        this.reconnectHandler = handler;
    }

    public void setToken(String token) {
        this.token = token;
    }

    /** 登录成功后保存凭据，断线时用于自动重新登录。 */
    public void setCredentials(String username, String password) {
        this.username = username;
        this.password = password;
    }

    public String host() {
        return host;
    }

    public Envelope request(String type, JsonObject data) throws Exception {
        String id = "c-" + System.nanoTime();
        Envelope envelope = new Envelope();
        envelope.id = id;
        envelope.type = type;
        envelope.ts = System.currentTimeMillis();
        envelope.data = data;

        CompletableFuture<Envelope> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            write(envelope);
        } catch (IOException e) {
            pending.remove(id);
            throw e;
        }
        return future.get(30, TimeUnit.SECONDS);
    }

    public void send(String type, JsonObject data) throws IOException {
        Envelope envelope = new Envelope();
        envelope.id = "c-" + System.nanoTime();
        envelope.type = type;
        envelope.ts = System.currentTimeMillis();
        envelope.data = data;
        write(envelope);
    }

    /** 上传媒体并返回服务端相对路径；任何一段失败都会抛异常。 */
    public String upload(byte[] data, String name, String mime) throws Exception {
        if (data == null || data.length == 0) {
            throw new IOException("文件为空");
        }
        JsonObject begin = new JsonObject();
        begin.addProperty("name", name);
        begin.addProperty("size", data.length);
        begin.addProperty("mime", mime);
        Envelope ready = request(MsgType.MEDIA_BEGIN, begin);
        if (ready.code != 0 || ready.data == null || !ready.data.has("uploadId")) {
            throw new IOException(ready.msg == null ? "上传被拒绝" : ready.msg);
        }
        String uploadId = ready.data.get("uploadId").getAsString();
        for (int offset = 0; offset < data.length; offset += CHUNK_BYTES) {
            int length = Math.min(CHUNK_BYTES, data.length - offset);
            writeBinary(Arrays.copyOfRange(data, offset, offset + length));
        }
        JsonObject end = new JsonObject();
        end.addProperty("uploadId", uploadId);
        Envelope result = request(MsgType.MEDIA_END, end);
        if (result.code != 0 || result.data == null || !result.data.has("path")) {
            throw new IOException(result.msg == null ? "上传失败" : result.msg);
        }
        return result.data.get("path").getAsString();
    }

    /** 通过 HTTP 取回媒体字节，校验登录态用的 token 与上传共用。 */
    public byte[] download(String mediaPath) throws Exception {
        String currentToken = token;
        if (currentToken == null) {
            throw new IOException("尚未登录");
        }
        String url = "http://" + host + ":" + Config.getInt("http.port", 8080) + "/api/media"
                + "?token=" + URLEncoder.encode(currentToken, StandardCharsets.UTF_8)
                + "&path=" + URLEncoder.encode(mediaPath, StandardCharsets.UTF_8);
        HttpResponse<byte[]> response = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("媒体下载失败，HTTP " + response.statusCode());
        }
        return response.body();
    }

    private Link openLink() throws IOException {
        Socket socket = new Socket(host, port);
        socket.setTcpNoDelay(true);
        return new Link(socket, socket.getInputStream(), socket.getOutputStream());
    }

    /** 切换当前连接并关闭上一代 socket，旧读线程随之退出。 */
    private void activate(Link next) {
        Link previous;
        synchronized (linkLock) {
            previous = link;
            link = next;
        }
        if (previous != null) {
            closeQuietly(previous.socket());
        }
    }

    private void write(Envelope envelope) throws IOException {
        Link current = link;
        synchronized (this) {
            Frame.json(Json.toJson(envelope)).writeTo(current.out());
        }
    }

    private void writeBinary(byte[] payload) throws IOException {
        Link current = link;
        synchronized (this) {
            new Frame(Frame.TYPE_BINARY, payload).writeTo(current.out());
        }
    }

    private void sendHeartbeat() {
        try {
            send(MsgType.PING, new JsonObject());
        } catch (Exception ignored) {
            // 断线由读线程统一处理
        }
    }

    private void readLoop(Link connection) {
        try {
            Frame frame;
            while ((frame = Frame.readFrom(connection.in())) != null) {
                if (frame.getType() != Frame.TYPE_JSON) {
                    // 二进制帧只用于上行，服务端不会下发
                    continue;
                }
                Envelope envelope = Json.fromJson(frame.text(), Envelope.class);
                if (envelope == null) {
                    continue;
                }
                if (MsgType.EVENT.equals(envelope.type)) {
                    if (isKicked(envelope)) {
                        // 同账号在其他端登录，主动断开且不再自动重连
                        closed = true;
                        closeQuietly(connection.socket());
                    }
                    eventHandler.accept(envelope);
                } else {
                    CompletableFuture<Envelope> future = pending.remove(envelope.id);
                    if (future != null) {
                        future.complete(envelope);
                    }
                }
            }
        } catch (Exception e) {
            if (!closed) {
                System.err.println("[CLIENT] 连接断开: " + e.getMessage());
            }
        } finally {
            failPending();
            if (!closed) {
                scheduleReconnect();
            }
        }
    }

    private static boolean isKicked(Envelope envelope) {
        return envelope.data != null && envelope.data.has("event")
                && "KICKED".equals(envelope.data.get("event").getAsString());
    }

    private void failPending() {
        for (CompletableFuture<Envelope> future : pending.values()) {
            future.completeExceptionally(new IOException("连接已断开"));
        }
        pending.clear();
    }

    /** 指数退避重连，成功后重新登录并通知界面刷新。 */
    private void scheduleReconnect() {
        if (username == null || password == null || !reconnecting.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                for (int attempt = 1; attempt <= MAX_RECONNECT_ATTEMPTS && !closed; attempt++) {
                    try {
                        Thread.sleep(Math.min(10_000L, 1000L * attempt));
                        if (closed) {
                            return;
                        }
                        Link next = openLink();
                        activate(next);
                        reader.submit(() -> readLoop(next));
                        Envelope response = loginAgain();
                        if (response != null && response.code == 0) {
                            System.out.println("[CLIENT] 已重新连接");
                            reconnectHandler.run();
                            return;
                        }
                    } catch (Exception ignored) {
                        // 继续下一次退避
                    }
                }
                System.err.println("[CLIENT] 自动重连失败");
            } finally {
                reconnecting.set(false);
            }
        }, "chat-reconnect");
        thread.setDaemon(true);
        thread.start();
    }

    private Envelope loginAgain() throws Exception {
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", password);
        Envelope response = request(MsgType.LOGIN, data);
        if (response.code == 0 && response.data != null && response.data.has("token")) {
            token = response.data.get("token").getAsString();
        }
        return response;
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 已经断开
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        reader.shutdownNow();
        heartbeat.shutdownNow();
        Link current = link;
        if (current != null) {
            current.socket().close();
        }
    }

    /** 一代连接，读线程只认自己这一代的流。 */
    private record Link(Socket socket, InputStream in, OutputStream out) {
    }
}
