import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

/** M11 回归：服务端转发、匿名媒体别名、文本禁止带媒体、头像独立文件、棋局邀请轮询与终局快照。 */
public class M11Test {
    private static final String TEST_PASSWORD = java.util.UUID.randomUUID().toString();

    static final class Client implements Closeable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;

        Client() throws IOException {
            socket = new Socket("127.0.0.1", 19000);
            socket.setSoTimeout(20_000);
            in = socket.getInputStream();
            out = socket.getOutputStream();
        }

        void send(Envelope env) throws IOException {
            synchronized (out) {
                Frame.json(Json.toJson(env)).writeTo(out);
            }
        }

        void sendBinary(byte[] payload) throws IOException {
            synchronized (out) {
                new Frame(Frame.TYPE_BINARY, payload).writeTo(out);
            }
        }

        Envelope read() throws IOException {
            Frame frame = Frame.readFrom(in);
            return frame == null ? null : Json.fromJson(frame.text(), Envelope.class);
        }

        Envelope waitAck(String id) throws IOException {
            for (int i = 0; i < 60; i++) {
                Envelope env = read();
                if (env == null) {
                    return null;
                }
                if (id.equals(env.id)) {
                    return env;
                }
            }
            return null;
        }

        Envelope waitEvent(String name) throws IOException {
            for (int i = 0; i < 60; i++) {
                Envelope env = read();
                if (env == null) {
                    return null;
                }
                if ("EVENT".equals(env.type) && env.data != null && env.data.has("event")
                        && name.equals(env.data.get("event").getAsString())) {
                    return env;
                }
            }
            return null;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    record Session(long userId, String token) {
    }

    static Envelope req(String id, String type, JsonObject data) {
        Envelope env = new Envelope();
        env.id = id;
        env.type = type;
        env.ts = System.currentTimeMillis();
        env.data = data;
        return env;
    }

    static JsonObject account(String username, String password, String nickname) {
        JsonObject json = new JsonObject();
        json.addProperty("username", username);
        json.addProperty("password", password);
        json.addProperty("nickname", nickname);
        return json;
    }

    static Session login(Client client, String username, String password, String tag)
            throws Exception {
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", password);
        client.send(req(tag, "LOGIN", data));
        Envelope response = client.waitAck(tag);
        check(tag, response.code, 0);
        return new Session(response.data.get("userId").getAsLong(),
                response.data.get("token").getAsString());
    }

    static void check(String name, Object actual, Object expected) {
        boolean ok = String.valueOf(actual).equals(String.valueOf(expected));
        System.out.println((ok ? "PASS " : "FAIL ") + name + " actual=" + actual + " expected=" + expected);
        if (!ok) {
            throw new IllegalStateException("断言失败: " + name);
        }
    }

    static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x3949AB));
        g.fillRect(0, 0, 48, 48);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static String upload(Client client, String tag, byte[] data, String name, String mime)
            throws Exception {
        JsonObject begin = new JsonObject();
        begin.addProperty("name", name);
        begin.addProperty("size", data.length);
        begin.addProperty("mime", mime);
        client.send(req(tag + "b", "MEDIA_BEGIN", begin));
        Envelope ready = client.waitAck(tag + "b");
        check(tag + "Begin", ready.code, 0);
        client.sendBinary(data);
        JsonObject end = new JsonObject();
        end.addProperty("uploadId", ready.data.get("uploadId").getAsString());
        client.send(req(tag + "e", "MEDIA_END", end));
        Envelope done = client.waitAck(tag + "e");
        check(tag + "End", done.code, 0);
        return done.data.get("path").getAsString();
    }

    static int httpMedia(String token, String path) throws Exception {
        String url = "http://127.0.0.1:18081/api/media?path="
                + URLEncoder.encode(path, StandardCharsets.UTF_8)
                + "&token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        int status = conn.getResponseCode();
        if (status == 200) {
            try (InputStream in = conn.getInputStream()) {
                in.readAllBytes();
            }
        }
        return status;
    }

    static JsonObject idData(String key, long value) {
        JsonObject data = new JsonObject();
        data.addProperty(key, value);
        return data;
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String nameA = "m11a_" + suffix;
        String nameB = "m11b_" + suffix;
        String nameC = "m11c_" + suffix;

        try (Client alice = new Client()) {
            alice.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "甲")));
            check("registerA", alice.waitAck("a1").code, 0);
            Session sessionA = login(alice, nameA, TEST_PASSWORD, "a2");

            try (Client bob = new Client()) {
                bob.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "乙")));
                check("registerB", bob.waitAck("b1").code, 0);
                Session sessionB = login(bob, nameB, TEST_PASSWORD, "b2");

                try (Client carol = new Client()) {
                    carol.send(req("c1", "REGISTER", account(nameC, TEST_PASSWORD, "丙")));
                    check("registerC", carol.waitAck("c1").code, 0);
                    Session sessionC = login(carol, nameC, TEST_PASSWORD, "c2");

                    JsonObject request = new JsonObject();
                    request.addProperty("toUserId", sessionB.userId());
                    alice.send(req("a3", "FRIEND_REQUEST", request));
                    check("friendRequest", alice.waitAck("a3").code, 0);
                    bob.waitEvent("FRIEND_REQUEST");
                    JsonObject handle = new JsonObject();
                    handle.addProperty("fromUserId", sessionA.userId());
                    handle.addProperty("accept", true);
                    bob.send(req("b3", "FRIEND_HANDLE", handle));
                    check("friendHandle", bob.waitAck("b3").code, 0);

                    JsonObject create = new JsonObject();
                    create.addProperty("name", "转发群" + suffix);
                    alice.send(req("a4", "GROUP_CREATE", create));
                    long groupId = alice.waitAck("a4").data.getAsJsonObject("group")
                            .get("id").getAsLong();
                    JsonObject invite = new JsonObject();
                    invite.addProperty("groupId", groupId);
                    invite.addProperty("userId", sessionB.userId());
                    alice.send(req("a5", "GROUP_INVITE", invite));
                    check("invite", alice.waitAck("a5").code, 0);
                    bob.waitEvent("GROUP_INVITE");

                    // 私聊媒体，B 转发到群
                    String path = upload(alice, "a6", png(), "shot.png", "image/png");
                    JsonObject image = new JsonObject();
                    image.addProperty("toUserId", sessionB.userId());
                    image.addProperty("kind", "image");
                    image.addProperty("mediaPath", path);
                    alice.send(req("a7", "CHAT_SEND", image));
                    Envelope sent = alice.waitAck("a7");
                    check("sendImage", sent.code, 0);
                    long messageId = sent.data.getAsJsonObject("message").get("id").getAsLong();
                    bob.waitEvent("CHAT_NEW");

                    JsonObject forward = new JsonObject();
                    forward.addProperty("messageId", messageId);
                    forward.addProperty("groupId", groupId);
                    bob.send(req("b4", "CHAT_FORWARD", forward));
                    Envelope forwarded = bob.waitAck("b4");
                    check("forwardImage", forwarded.code, 0);
                    check("forwardKind", forwarded.data.getAsJsonObject("message")
                            .get("kind").getAsString(), "image");
                    check("forwardPath", forwarded.data.getAsJsonObject("message")
                            .get("mediaPath").getAsString(), path);
                    check("memberCanReadForward", httpMedia(sessionB.token(), path), 200);
                    check("strangerCannotRead", httpMedia(sessionC.token(), path), 404);

                    JsonObject textWithMedia = new JsonObject();
                    textWithMedia.addProperty("toUserId", sessionB.userId());
                    textWithMedia.addProperty("content", "带媒体的文本");
                    textWithMedia.addProperty("mediaPath", path);
                    alice.send(req("a8", "CHAT_SEND", textWithMedia));
                    check("textMediaRejected", alice.waitAck("a8").code, 1003);

                    // 匿名媒体使用不含用户 ID 的别名
                    JsonObject toggle = new JsonObject();
                    toggle.addProperty("groupId", groupId);
                    toggle.addProperty("enabled", true);
                    alice.send(req("a9", "ANON_TOGGLE", toggle));
                    check("anonOn", alice.waitAck("a9").code, 0);
                    bob.waitEvent("ANON_STATE");

                    String anonSource = upload(alice, "a10", png(), "anon.png", "image/png");
                    JsonObject anonImage = new JsonObject();
                    anonImage.addProperty("scope", "group");
                    anonImage.addProperty("groupId", groupId);
                    anonImage.addProperty("kind", "image");
                    anonImage.addProperty("mediaPath", anonSource);
                    alice.send(req("a11", "CHAT_SEND", anonImage));
                    Envelope anonSent = alice.waitAck("a11");
                    check("anonSend", anonSent.code, 0);
                    String anonPath = anonSent.data.getAsJsonObject("message")
                            .get("mediaPath").getAsString();
                    check("anonAliasPrefix", anonPath.startsWith("anon/"), true);
                    check("anonAliasNoUserId", anonPath.contains(String.valueOf(sessionA.userId())), false);
                    bob.waitEvent("CHAT_NEW");

                    JsonObject history = new JsonObject();
                    history.addProperty("groupId", groupId);
                    history.addProperty("beforeId", 0);
                    bob.send(req("b5", "CHAT_HISTORY", history));
                    Envelope historyEnv = bob.waitAck("b5");
                    String historyPath = null;
                    for (var element : historyEnv.data.getAsJsonArray("messages")) {
                        JsonObject item = element.getAsJsonObject();
                        if (item.has("mediaPath") && !item.get("mediaPath").isJsonNull()) {
                            String value = item.get("mediaPath").getAsString();
                            if (value.startsWith("anon/")) {
                                historyPath = value;
                            }
                        }
                    }
                    check("anonHistory", historyPath, anonPath);
                    check("memberAnonMedia", httpMedia(sessionB.token(), anonPath), 200);
                    check("strangerAnonMedia", httpMedia(sessionC.token(), anonPath), 404);

                    JsonObject toggleOff = new JsonObject();
                    toggleOff.addProperty("groupId", groupId);
                    toggleOff.addProperty("enabled", false);
                    alice.send(req("a12", "ANON_TOGGLE", toggleOff));
                    check("anonOff", alice.waitAck("a12").code, 0);

                    // 头像独立文件与授权
                    String source = upload(alice, "a13", png(), "avatar.png", "image/png");
                    JsonObject profile = new JsonObject();
                    profile.addProperty("avatarPath", source);
                    alice.send(req("a14", "PROFILE_UPDATE", profile));
                    Envelope updated = alice.waitAck("a14");
                    check("avatarUpdate", updated.code, 0);
                    String avatar = updated.data.getAsJsonObject("user")
                            .get("avatarPath").getAsString();
                    check("avatarIsolated", avatar.contains("/avatar-"), true);
                    check("avatarNotSource", avatar.equals(source), false);
                    check("friendReadsAvatar", httpMedia(sessionB.token(), avatar), 200);
                    check("strangerReadsAvatar", httpMedia(sessionC.token(), avatar), 200);
                    check("sourceStillPrivate", httpMedia(sessionB.token(), source), 404);

                    // 棋局：邀请、待接受轮询、接受、五连、终局快照
                    JsonObject gameInvite = new JsonObject();
                    gameInvite.addProperty("toUserId", sessionB.userId());
                    alice.send(req("g1", "GAME_INVITE", gameInvite));
                    Envelope invited = alice.waitAck("g1");
                    check("gameInvite", invited.code, 0);
                    long gameId = invited.data.get("gameId").getAsLong();
                    bob.waitEvent("GAME_INVITE");

                    bob.send(req("g2", "GAME_PENDING", new JsonObject()));
                    Envelope pending = bob.waitAck("g2");
                    check("gamePending", pending.data.getAsJsonArray("invites").size(), 1);
                    check("gamePendingId", pending.data.getAsJsonArray("invites").get(0)
                            .getAsJsonObject().get("gameId").getAsLong(), gameId);

                    JsonObject accept = new JsonObject();
                    accept.addProperty("gameId", gameId);
                    bob.send(req("g3", "GAME_ACCEPT", accept));
                    check("gameAccept", bob.waitAck("g3").code, 0);
                    alice.waitEvent("GAME_START");

                    long idA = sessionA.userId();
                    long idB = sessionB.userId();
                    int[][] moves = {{0, 0}, {0, 1}, {1, 0}, {1, 1}, {2, 0}, {2, 1}, {3, 0}, {3, 1}, {4, 0}};
                    for (int i = 0; i < moves.length; i++) {
                        Client mover = i % 2 == 0 ? alice : bob;
                        JsonObject move = new JsonObject();
                        move.addProperty("gameId", gameId);
                        move.addProperty("x", moves[i][0]);
                        move.addProperty("y", moves[i][1]);
                        mover.send(req("mv" + i, "GAME_MOVE", move));
                        check("move" + i, mover.waitAck("mv" + i).code, 0);
                    }
                    Envelope end = bob.waitEvent("GAME_END");
                    check("gameWinner", end.data.get("winnerId").getAsLong(), idA);

                    bob.send(req("g4", "GAME_STATE", idData("gameId", gameId)));
                    Envelope snapshot = bob.waitAck("g4");
                    check("snapshotCode", snapshot.code, 0);
                    check("snapshotFinished", snapshot.data.get("finished").getAsBoolean(), true);
                    check("snapshotWinner", snapshot.data.get("winnerId").getAsLong(), idA);
                    check("snapshotMoves", snapshot.data.getAsJsonArray("moves").size(), 9);
                }
            }
        }
        System.out.println("M11_ALL_PASS");
    }
}

