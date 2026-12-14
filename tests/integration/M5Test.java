import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** M5 网页端冒烟：静态页、登录、RPC 鉴权、SSE 推送、HTTP 媒体上传下载。 */
public class M5Test {
    private static final String TEST_PASSWORD = java.util.UUID.randomUUID().toString();

    static final String BASE = "http://127.0.0.1:18081";

    static String text(String path) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        int status = conn.getResponseCode();
        check("status " + path, status, 200);
        try (InputStream in = conn.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static JsonObject postJson(String path, JsonObject body, String token) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        try (OutputStream out = conn.getOutputStream()) {
            out.write(Json.toJson(body).getBytes(StandardCharsets.UTF_8));
        }
        InputStream in = conn.getResponseCode() >= 400
                ? conn.getErrorStream() : conn.getInputStream();
        try (InputStream source = in) {
            return Json.fromJson(new String(source.readAllBytes(), StandardCharsets.UTF_8), JsonObject.class);
        }
    }

    static JsonObject rpc(String token, String type, JsonObject data) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("type", type);
        body.add("data", data);
        return postJson("/api/rpc", body, token);
    }

    static JsonObject account(String username, String password, String nickname) {
        JsonObject json = new JsonObject();
        json.addProperty("username", username);
        json.addProperty("password", password);
        json.addProperty("nickname", nickname);
        return json;
    }

    static void check(String name, Object actual, Object expected) {
        boolean ok = String.valueOf(actual).equals(String.valueOf(expected));
        System.out.println((ok ? "PASS " : "FAIL ") + name + " actual=" + actual + " expected=" + expected);
        if (!ok) {
            throw new IllegalStateException("断言失败: " + name);
        }
    }

    static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(48, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x43A047));
        g.fillRect(0, 0, 48, 32);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /** 打开 SSE，读到 READY 后返回连接；后续事件由 readEvent 读取。 */
    record Sse(HttpURLConnection conn, BufferedReader reader) {
    }

    static Sse openSse(String token) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(
                BASE + "/api/events?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8))
                .openConnection();
        conn.setReadTimeout(10_000);
        conn.setRequestProperty("Accept", "text/event-stream");
        check("sseStatus", conn.getResponseCode(), 200);
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
        JsonObject ready = readEvent(reader);
        check("sseReady", ready.getAsJsonObject("data").get("event").getAsString(), "READY");
        return new Sse(conn, reader);
    }

    static JsonObject readEvent(BufferedReader reader) throws Exception {
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data: ")) {
                return Json.fromJson(line.substring(6), JsonObject.class);
            }
        }
        throw new IllegalStateException("SSE 提前结束");
    }

    static JsonObject uploadMedia(String token, byte[] data, String name, String mime) throws Exception {
        String url = BASE + "/api/media?name=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                + "&mime=" + URLEncoder.encode(mime, StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        try (OutputStream out = conn.getOutputStream()) {
            out.write(data);
        }
        InputStream in = conn.getResponseCode() >= 400
                ? conn.getErrorStream() : conn.getInputStream();
        try (InputStream source = in) {
            return Json.fromJson(new String(source.readAllBytes(), StandardCharsets.UTF_8), JsonObject.class);
        }
    }

    static byte[] download(String token, String path) throws Exception {
        String url = BASE + "/api/media?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8)
                + "&token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        check("downloadStatus", conn.getResponseCode(), 200);
        try (InputStream in = conn.getInputStream()) {
            return in.readAllBytes();
        }
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String page = text("/");
        check("indexHasBrand", page.contains("实时聊天室"), true);
        check("styleServed", text("/style.css").contains("--accent"), true);
        check("appServed", text("/app.js").contains("/api/rpc"), true);

        JsonObject alice = postJson("/api/register", account("m5a_" + suffix, TEST_PASSWORD, "网页A"), null);
        check("registerA", alice.get("code").getAsInt(), 0);
        JsonObject bob = postJson("/api/register", account("m5b_" + suffix, TEST_PASSWORD, "网页B"), null);
        check("registerB", bob.get("code").getAsInt(), 0);

        JsonObject loginA = postJson("/api/login",
                account("m5a_" + suffix, TEST_PASSWORD, ""), null);
        check("loginA", loginA.get("code").getAsInt(), 0);
        String tokenA = loginA.getAsJsonObject("data").get("token").getAsString();
        long idA = loginA.getAsJsonObject("data").get("userId").getAsLong();

        JsonObject loginB = postJson("/api/login",
                account("m5b_" + suffix, TEST_PASSWORD, ""), null);
        String tokenB = loginB.getAsJsonObject("data").get("token").getAsString();
        long idB = loginB.getAsJsonObject("data").get("userId").getAsLong();

        check("rpcNeedsToken", rpc(null, "FRIEND_LIST", new JsonObject()).get("code").getAsInt(), 1004);
        check("rpcUnknownType", rpc(tokenA, "NOT_A_TYPE", new JsonObject()).get("code").getAsInt(), 1003);

        JsonObject request = new JsonObject();
        request.addProperty("toUserId", idB);
        check("request", rpc(tokenA, "FRIEND_REQUEST", request).get("code").getAsInt(), 0);
        JsonObject handle = new JsonObject();
        handle.addProperty("fromUserId", idA);
        handle.addProperty("accept", true);
        check("handle", rpc(tokenB, "FRIEND_HANDLE", handle).get("code").getAsInt(), 0);

        Sse sse = openSse(tokenB);
        JsonObject message = new JsonObject();
        message.addProperty("toUserId", idB);
        message.addProperty("content", "来自网页的问候");
        JsonObject sent = rpc(tokenA, "CHAT_SEND", message);
        check("rpcSend", sent.get("code").getAsInt(), 0);

        JsonObject event = readEvent(sse.reader());
        check("sseType", event.get("type").getAsString(), "EVENT");
        JsonObject payload = event.getAsJsonObject("data");
        check("sseEvent", payload.get("event").getAsString(), "CHAT_NEW");
        check("sseContent", payload.getAsJsonObject("message").get("content").getAsString(), "来自网页的问候");

        byte[] image = png();
        JsonObject uploaded = uploadMedia(tokenB, image, "web.png", "image/png");
        check("uploadCode", uploaded.get("code").getAsInt(), 0);
        String path = uploaded.getAsJsonObject("data").get("path").getAsString();
        check("downloadBytes", Arrays.equals(download(tokenB, path), image), true);

        JsonObject noAuthUpload = uploadMedia("bad-token", image, "x.png", "image/png");
        check("uploadNeedsToken", noAuthUpload.get("code").getAsInt(), 1004);

        JsonObject mediaMessage = new JsonObject();
        mediaMessage.addProperty("toUserId", idA);
        mediaMessage.addProperty("kind", "image");
        mediaMessage.addProperty("mediaPath", path);
        check("sendImage", rpc(tokenB, "CHAT_SEND", mediaMessage).get("code").getAsInt(), 0);
        check("recipientDownload", Arrays.equals(download(tokenA, path), image), true);

        JsonObject history = new JsonObject();
        history.addProperty("peerId", idB);
        history.addProperty("beforeId", 0);
        JsonObject historyResult = rpc(tokenA, "CHAT_HISTORY", history);
        check("historyCode", historyResult.get("code").getAsInt(), 0);
        JsonObject last = null;
        for (var element : historyResult.getAsJsonObject("data").getAsJsonArray("messages")) {
            last = element.getAsJsonObject();
        }
        check("historyKind", last.get("kind").getAsString(), "image");
        check("historyPath", last.get("mediaPath").getAsString(), path);

        JsonObject groups = rpc(tokenA, "GROUP_LIST", new JsonObject());
        check("groupList", groups.get("code").getAsInt(), 0);

        JsonObject close = postJson("/api/logout", new JsonObject(), tokenB);
        check("logout", close.get("code").getAsInt(), 0);
        sse.conn().disconnect();
        System.out.println("M5_ALL_PASS");
    }
}

