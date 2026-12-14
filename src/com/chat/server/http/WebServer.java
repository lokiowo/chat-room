package com.chat.server.http;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Json;
import com.chat.server.db.Db;
import com.chat.server.game.GameService;
import com.chat.server.game.PartyService;
import com.chat.server.media.MediaStore;
import com.chat.server.net.ChannelRegistry;
import com.chat.server.service.AuthService;
import com.chat.server.service.FriendService;
import com.chat.server.service.GroupService;
import com.chat.server.service.MessageService;
import com.chat.server.service.ProfileService;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 网页端入口：静态页、认证、RPC、SSE、媒体上传下载都在 8080 一个端口。
 */
public final class WebServer {

    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final int UPLOAD_CHUNK_BYTES = 60 * 1024;

    private static final Map<String, String> STATIC_FILES = Map.of(
            "/", "index.html",
            "/index.html", "index.html",
            "/style.css", "style.css",
            "/party.js", "party.js",
            "/app.js", "app.js");
    private static final Map<String, String> CONTENT_TYPES = Map.of(
            "index.html", "text/html; charset=utf-8",
            "style.css", "text/css; charset=utf-8",
            "party.js", "application/javascript; charset=utf-8",
            "app.js", "application/javascript; charset=utf-8");

    private final HttpServer server;
    private final AuthService authService;
    private final MediaStore mediaStore;
    private final FriendService friendService;
    private final MessageService messageService;
    private final GroupService groupService;
    private final ProfileService profileService;
    private final GameService gameService;
    private final PartyService partyService;
    private final SseHub sseHub;

    public WebServer(int port, AuthService authService, MediaStore mediaStore,
                     ChannelRegistry registry, FriendService friendService,
                     MessageService messageService, GroupService groupService,
                     ProfileService profileService, GameService gameService) throws IOException {
        this.authService = authService;
        this.mediaStore = mediaStore;
        this.friendService = friendService;
        this.messageService = messageService;
        this.groupService = groupService;
        this.profileService = profileService;
        this.gameService = gameService;
        this.partyService = new PartyService(registry);
        this.sseHub = new SseHub(registry, friendService, messageService);

        server = HttpServer.create(new InetSocketAddress(port), 0);
        // 必须指定线程池，否则一条长连接会堵住整个服务
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/health", this::handleHealth);
        server.createContext("/api/register", exchange -> handleAuth(exchange, MsgType.REGISTER));
        server.createContext("/api/login", exchange -> handleAuth(exchange, MsgType.LOGIN));
        server.createContext("/api/logout", this::handleLogout);
        server.createContext("/api/rpc", this::handleRpc);
        server.createContext("/api/events", this::handleEvents);
        server.createContext("/api/media", this::handleMedia);
        server.createContext("/", this::handleStatic);
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(0);
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        boolean up = Db.isAlive();
        String body = up ? "{\"code\":0,\"db\":\"up\"}" : "{\"code\":0,\"db\":\"down\"}";
        write(exchange, 200, body);
    }

    private void handleAuth(HttpExchange exchange, String type) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            writeEnvelope(exchange, 405, fail(ErrorCode.INVALID_INPUT, "仅支持 POST"));
            return;
        }
        try {
            JsonObject data = parseBody(exchange);
            if (data == null) {
                writeEnvelope(exchange, 400, fail(ErrorCode.INVALID_INPUT, "请求体必须是 JSON 对象"));
                return;
            }
            String ip = exchange.getRemoteAddress().getAddress().getHostAddress();
            Envelope result = MsgType.REGISTER.equals(type)
                    ? authService.register(data)
                    : authService.login(data, ip, "web");
            result.id = "s-" + System.nanoTime();
            writeEnvelope(exchange, 200, result);
        } catch (RuntimeException e) {
            System.err.println("[HTTP] 认证请求异常: " + e.getMessage());
            writeEnvelope(exchange, 500, fail(ErrorCode.INTERNAL, "服务端内部错误"));
        }
    }

    private void handleLogout(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            writeEnvelope(exchange, 405, fail(ErrorCode.INVALID_INPUT, "仅支持 POST"));
            return;
        }
        try {
            String token = bearerToken(exchange);
            if (token == null) {
                JsonObject data = parseBody(exchange);
                if (data != null && data.has("token") && !data.get("token").isJsonNull()) {
                    token = data.get("token").getAsString();
                }
            }
            sseHub.close(token);
            Envelope result = authService.logout(token);
            result.id = "s-" + System.nanoTime();
            writeEnvelope(exchange, 200, result);
        } catch (RuntimeException e) {
            System.err.println("[HTTP] 登出异常: " + e.getMessage());
            writeEnvelope(exchange, 500, fail(ErrorCode.INTERNAL, "服务端内部错误"));
        }
    }

    /** 与 TCP 共用的业务入口，类型白名单决定可调用范围。 */
    private void handleRpc(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            writeEnvelope(exchange, 405, fail(ErrorCode.INVALID_INPUT, "仅支持 POST"));
            return;
        }
        Long userId = authService.userIdOf(bearerToken(exchange));
        if (userId == null) {
            writeEnvelope(exchange, 401, fail(ErrorCode.UNAUTHORIZED, "请先登录"));
            return;
        }
        JsonObject body = parseBody(exchange);
        if (body == null || !body.has("type") || !body.get("type").isJsonPrimitive()) {
            writeEnvelope(exchange, 200, fail(ErrorCode.INVALID_INPUT, "缺少操作类型"));
            return;
        }
        JsonObject data = body.has("data") && body.get("data").isJsonObject()
                ? body.getAsJsonObject("data") : new JsonObject();
        Envelope result = dispatch(userId, body.get("type").getAsString(), data);
        result.id = "w-" + System.nanoTime();
        writeEnvelope(exchange, 200, result);
    }

    private Envelope dispatch(long userId, String type, JsonObject data) {
        return switch (type) {
            case MsgType.FRIEND_SEARCH -> friendService.search(userId, data);
            case MsgType.FRIEND_REQUEST -> friendService.request(userId, data);
            case MsgType.FRIEND_HANDLE -> friendService.handle(userId, data);
            case MsgType.FRIEND_LIST -> friendService.list(userId);
            case MsgType.FRIEND_DELETE -> friendService.delete(userId, data);
            case MsgType.PROFILE_UPDATE -> profileService.update(userId, data);
            case MsgType.CHAT_SEND -> messageService.send(userId, data);
            case MsgType.CHAT_HISTORY -> messageService.history(userId, data);
            case MsgType.CHAT_READ -> messageService.read(userId, data);
            case MsgType.CHAT_RECALL -> messageService.recall(userId, data);
            case MsgType.CHAT_FORWARD -> messageService.forward(userId, data);
            case MsgType.CONV_LIST -> messageService.conversations(userId);
            case MsgType.GROUP_CREATE -> groupService.create(userId, data);
            case MsgType.GROUP_LIST -> groupService.list(userId);
            case MsgType.GROUP_INFO -> groupService.info(userId, data);
            case MsgType.GROUP_INVITE -> groupService.invite(userId, data);
            case MsgType.GROUP_QUIT -> groupService.quit(userId, data);
            case MsgType.GROUP_DISMISS -> groupService.dismiss(userId, data);
            case MsgType.ANON_TOGGLE -> groupService.toggleAnon(userId, data);
            case MsgType.ANON_REROLL -> groupService.reroll(userId, data);
            case "PARTY" -> partyService.handle(userId, data);
            case MsgType.GAME_INVITE -> gameService.invite(userId, data);
            case MsgType.GAME_ACCEPT -> gameService.accept(userId, data);
            case MsgType.GAME_DECLINE -> gameService.decline(userId, data);
            case MsgType.GAME_MOVE -> gameService.move(userId, data);
            case MsgType.GAME_RESIGN -> gameService.resign(userId, data);
            case MsgType.GAME_STATE -> gameService.state(userId, data);
            case MsgType.GAME_PENDING -> gameService.pending(userId, data);
            default -> fail(ErrorCode.INVALID_INPUT, "不支持的操作");
        };
    }

    /** SSE 长连接：鉴权通过后由 SseHub 接管，本方法阻塞到连接断开。 */
    private void handleEvents(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            writeEnvelope(exchange, 405, fail(ErrorCode.INVALID_INPUT, "仅支持 GET"));
            return;
        }
        String token = parseQuery(exchange.getRequestURI().getRawQuery()).get("token");
        if (token == null || token.isBlank()) {
            token = bearerToken(exchange);
        }
        Long userId = authService.userIdOf(token);
        if (userId == null) {
            writeEnvelope(exchange, 401, fail(ErrorCode.UNAUTHORIZED, "请先登录"));
            return;
        }
        sseHub.open(userId, token, exchange);
    }

    /** 下载走 GET，上传走 POST 原始字节（浏览器直接发 Blob，避免 multipart 解析）。 */
    private void handleMedia(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if ("POST".equalsIgnoreCase(method)) {
            handleMediaUpload(exchange);
            return;
        }
        if (!"GET".equalsIgnoreCase(method)) {
            writeEnvelope(exchange, 405, fail(ErrorCode.INVALID_INPUT, "仅支持 GET/POST"));
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String token = query.get("token");
        if (token == null || token.isBlank()) {
            token = bearerToken(exchange);
        }
        Long userId = authService.userIdOf(token);
        if (userId == null) {
            writeEnvelope(exchange, 401, fail(ErrorCode.UNAUTHORIZED, "请先登录"));
            return;
        }
        String path = query.get("path");
        if (path != null && path.startsWith("anon/")) {
            path = messageService.resolveAnonMedia(userId, path);
            if (path == null) {
                writeEnvelope(exchange, 404, fail(ErrorCode.NOT_FOUND, "文件不存在"));
                return;
            }
        }
        Path file = mediaStore.resolve(path);
        // 文件不存在与无权限统一返回 404，避免探测他人媒体
        if (file == null || !messageService.canAccessMedia(userId, path)) {
            writeEnvelope(exchange, 404, fail(ErrorCode.NOT_FOUND, "文件不存在"));
            return;
        }
        byte[] bytes = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", mediaStore.mimeOf(path));
        exchange.getResponseHeaders().set("Cache-Control", "private, max-age=86400");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void handleMediaUpload(HttpExchange exchange) throws IOException {
        Long userId = authService.userIdOf(bearerToken(exchange));
        if (userId == null) {
            writeEnvelope(exchange, 401, fail(ErrorCode.UNAUTHORIZED, "请先登录"));
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String name = query.getOrDefault("name", "upload");
        String mime = query.get("mime");
        long declared = contentLength(exchange);
        if (declared <= 0) {
            writeEnvelope(exchange, 200, fail(ErrorCode.MEDIA_LIMIT, "缺少或非法的文件大小"));
            return;
        }
        MediaStore.Upload upload = null;
        try {
            upload = mediaStore.begin(userId, name, mime, declared);
            try (InputStream in = exchange.getRequestBody()) {
                byte[] buffer = new byte[UPLOAD_CHUNK_BYTES];
                long total = 0;
                int read;
                while ((read = in.read(buffer)) > 0) {
                    total += read;
                    if (total > declared) {
                        throw new MediaStore.MediaException("上传内容超过声明大小");
                    }
                    mediaStore.append(upload, Arrays.copyOf(buffer, read));
                }
            }
            String path = mediaStore.finish(upload);
            JsonObject payload = new JsonObject();
            payload.addProperty("path", path);
            payload.addProperty("size", declared);
            writeEnvelope(exchange, 200, ok("上传完成", payload));
        } catch (MediaStore.MediaException e) {
            mediaStore.abort(upload);
            writeEnvelope(exchange, 200, fail(ErrorCode.MEDIA_LIMIT, e.getMessage()));
        }
    }

    private long contentLength(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("Content-Length");
        if (value == null) {
            return -1;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void handleStatic(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            writeEnvelope(exchange, 405, fail(ErrorCode.INVALID_INPUT, "仅支持 GET"));
            return;
        }
        String file = STATIC_FILES.get(exchange.getRequestURI().getPath());
        if (file == null) {
            writeEnvelope(exchange, 404, fail(ErrorCode.NOT_FOUND, "页面不存在"));
            return;
        }
        Path target = Path.of("web").resolve(file);
        if (!Files.isRegularFile(target)) {
            writeEnvelope(exchange, 404, fail(ErrorCode.NOT_FOUND, "静态资源缺失"));
            return;
        }
        byte[] bytes = Files.readAllBytes(target);
        exchange.getResponseHeaders().set("Content-Type", CONTENT_TYPES.get(file));
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int index = pair.indexOf('=');
            if (index <= 0) {
                continue;
            }
            String key = URLDecoder.decode(pair.substring(0, index), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8);
            map.put(key, value);
        }
        return map;
    }

    private String bearerToken(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        return header.substring("Bearer ".length()).trim();
    }

    private JsonObject parseBody(HttpExchange exchange) {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) return null;
            String body = new String(bytes, StandardCharsets.UTF_8);
            if (body.isBlank()) {
                return null;
            }
            return Json.fromJson(body, JsonObject.class);
        } catch (Exception e) {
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

    private void writeEnvelope(HttpExchange exchange, int status, Envelope env) throws IOException {
        write(exchange, status, Json.toJson(env));
    }

    private void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
