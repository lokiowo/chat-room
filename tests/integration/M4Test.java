import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/** M4 冒烟测试：媒体上传、超限、下载鉴权、图片/表情/语音/群媒体消息。 */
public class M4Test {
    private static final String TEST_PASSWORD = java.util.UUID.randomUUID().toString();

    static final class Client implements Closeable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;

        Client() throws IOException {
            socket = new Socket("127.0.0.1", 19000);
            socket.setSoTimeout(15_000);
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
            for (int i = 0; i < 30; i++) {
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
            for (int i = 0; i < 30; i++) {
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

    record Session(long userId, String token) {
    }

    static Session login(Client client, String username, String password, String tag) throws Exception {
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

    static byte[] png() throws IOException {
        BufferedImage image = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x1E88E5));
        g.fillRect(0, 0, 64, 48);
        g.setColor(Color.WHITE);
        g.drawLine(0, 0, 64, 48);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static byte[] wav(int durationMs) throws IOException {
        AudioFormat format = new AudioFormat(16_000f, 16, 1, true, false);
        int frames = 16_000 * durationMs / 1000;
        byte[] pcm = new byte[frames * 2];
        AudioInputStream stream = new AudioInputStream(
                new ByteArrayInputStream(pcm), format, frames);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AudioSystem.write(stream, AudioFileFormat.Type.WAVE, out);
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
        check(tag + "Begin", ready == null ? "null" : ready.code, 0);
        String uploadId = ready.data.get("uploadId").getAsString();

        int chunk = 60 * 1024;
        for (int offset = 0; offset < data.length; offset += chunk) {
            int length = Math.min(chunk, data.length - offset);
            client.sendBinary(Arrays.copyOfRange(data, offset, offset + length));
        }

        JsonObject end = new JsonObject();
        end.addProperty("uploadId", uploadId);
        client.send(req(tag + "e", "MEDIA_END", end));
        Envelope done = client.waitAck(tag + "e");
        check(tag + "End", done == null ? "null" : done.code, 0);
        check(tag + "Size", done.data.get("size").getAsLong(), (long) data.length);
        return done.data.get("path").getAsString();
    }

    static JsonObject imageMessage(Long toUserId, Long groupId, String kind, String path) {
        JsonObject data = new JsonObject();
        if (groupId == null) {
            data.addProperty("toUserId", toUserId);
        } else {
            data.addProperty("scope", "group");
            data.addProperty("groupId", groupId);
        }
        data.addProperty("kind", kind);
        data.addProperty("mediaPath", path);
        return data;
    }

    record HttpResult(int status, byte[] body) {
    }

    static HttpResult httpGet(String token, String path) throws Exception {
        String url = "http://127.0.0.1:18081/api/media?path="
                + URLEncoder.encode(path, StandardCharsets.UTF_8);
        if (token != null) {
            url += "&token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        int status = conn.getResponseCode();
        if (status != 200) {
            return new HttpResult(status, new byte[0]);
        }
        try (InputStream in = conn.getInputStream()) {
            return new HttpResult(status, in.readAllBytes());
        }
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String nameA = "m4a_" + suffix;
        String nameB = "m4b_" + suffix;
        String nameC = "m4c_" + suffix;

        try (Client alice = new Client()) {
            alice.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "Alice")));
            check("registerAlice", alice.waitAck("a1").code, 0);
            Session sessionA = login(alice, nameA, TEST_PASSWORD, "a2");

            try (Client stranger = new Client()) {
                JsonObject begin = new JsonObject();
                begin.addProperty("name", "x.png");
                begin.addProperty("size", 100);
                begin.addProperty("mime", "image/png");
                stranger.send(req("s1", "MEDIA_BEGIN", begin));
                check("uploadNeedsLogin", stranger.waitAck("s1").code, 1004);
            }

            try (Client bob = new Client()) {
                bob.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "Bob")));
                check("registerBob", bob.waitAck("b1").code, 0);
                Session sessionB = login(bob, nameB, TEST_PASSWORD, "b2");

                JsonObject friendRequest = new JsonObject();
                friendRequest.addProperty("toUserId", sessionB.userId());
                alice.send(req("a3", "FRIEND_REQUEST", friendRequest));
                check("friendRequest", alice.waitAck("a3").code, 0);
                Envelope incoming = bob.waitEvent("FRIEND_REQUEST");
                check("friendEvent", incoming.data.get("event").getAsString(), "FRIEND_REQUEST");

                JsonObject handle = new JsonObject();
                handle.addProperty("fromUserId", sessionA.userId());
                handle.addProperty("accept", true);
                bob.send(req("b3", "FRIEND_HANDLE", handle));
                check("friendHandle", bob.waitAck("b3").code, 0);

                byte[] image = png();
                String path = upload(alice, "a4", image, "shot.png", "image/png");
                check("uploadPathPrefix", path.startsWith("uploads/"), true);
                check("uploadPathHasOwner", path.split("/").length, 4);
                check("uploadFileExists", Files.exists(Path.of(path)), true);

                byte[] downloaded = httpGet(sessionA.token(), path).body();
                check("httpDownload", Arrays.equals(downloaded, image), true);
                check("httpNeedsToken", httpGet(null, path).status(), 401);
                // 未发送前，好友也不能读别人的上传
                check("friendCannotReadUnsent", httpGet(sessionB.token(), path).status(), 404);

                // 超限、类型不符、声明与实际不符
                JsonObject oversize = new JsonObject();
                oversize.addProperty("name", "big.png");
                oversize.addProperty("size", 11 * 1024 * 1024);
                oversize.addProperty("mime", "image/png");
                alice.send(req("a5", "MEDIA_BEGIN", oversize));
                check("oversizeRejected", alice.waitAck("a5").code, 1009);

                JsonObject badMime = new JsonObject();
                badMime.addProperty("name", "x.txt");
                badMime.addProperty("size", 100);
                badMime.addProperty("mime", "text/plain");
                alice.send(req("a6", "MEDIA_BEGIN", badMime));
                check("badMimeRejected", alice.waitAck("a6").code, 1009);

                JsonObject shortBegin = new JsonObject();
                shortBegin.addProperty("name", "s.png");
                shortBegin.addProperty("size", 500);
                shortBegin.addProperty("mime", "image/png");
                alice.send(req("a7", "MEDIA_BEGIN", shortBegin));
                Envelope readyShort = alice.waitAck("a7");
                check("shortBegin", readyShort.code, 0);
                alice.sendBinary(new byte[10]);
                JsonObject shortEnd = new JsonObject();
                shortEnd.addProperty("uploadId", readyShort.data.get("uploadId").getAsString());
                alice.send(req("a8", "MEDIA_END", shortEnd));
                check("incompleteRejected", alice.waitAck("a8").code, 1009);

                // 内容不是 PNG，不能靠扩展名蒙混
                JsonObject fakeBegin = new JsonObject();
                fakeBegin.addProperty("name", "fake.png");
                fakeBegin.addProperty("size", 8);
                fakeBegin.addProperty("mime", "image/png");
                alice.send(req("af1", "MEDIA_BEGIN", fakeBegin));
                Envelope fakeReady = alice.waitAck("af1");
                check("fakeBegin", fakeReady.code, 0);
                alice.sendBinary("not-png!".getBytes(StandardCharsets.UTF_8));
                JsonObject fakeEnd = new JsonObject();
                fakeEnd.addProperty("uploadId", fakeReady.data.get("uploadId").getAsString());
                alice.send(req("af2", "MEDIA_END", fakeEnd));
                check("signatureRejected", alice.waitAck("af2").code, 1009);

                // 图片消息：发送方 ACK、接收方事件、历史分页都要带 mediaPath
                alice.send(req("a9", "CHAT_SEND", imageMessage(sessionB.userId(), null, "image", path)));
                Envelope sent = alice.waitAck("a9");
                check("imageSend", sent.code, 0);
                check("imageAckPath", sent.data.getAsJsonObject("message")
                        .get("mediaPath").getAsString(), path);
                JsonObject received = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("imageEventKind", received.get("kind").getAsString(), "image");
                check("imageEventPath", received.get("mediaPath").getAsString(), path);
                // 发送后，接收方可以读；但不能把别人的文件当自己的发出去
                check("receiverCanRead", Arrays.equals(httpGet(sessionB.token(), path).body(), image), true);
                bob.send(req("b0", "CHAT_SEND", imageMessage(sessionA.userId(), null, "image", path)));
                check("notOwnerCannotSend", bob.waitAck("b0").code, 1009);

                JsonObject history = new JsonObject();
                history.addProperty("peerId", sessionA.userId());
                history.addProperty("beforeId", 0);
                bob.send(req("b4", "CHAT_HISTORY", history));
                Envelope historyAck = bob.waitAck("b4");
                check("historyAck", historyAck.code, 0);
                JsonObject lastMessage = null;
                for (var element : historyAck.data.getAsJsonArray("messages")) {
                    lastMessage = element.getAsJsonObject();
                }
                check("historyKind", lastMessage.get("kind").getAsString(), "image");
                check("historyPath", lastMessage.get("mediaPath").getAsString(), path);

                // 伪造或越界路径必须被拒绝
                alice.send(req("a10", "CHAT_SEND", imageMessage(
                        sessionB.userId(), null, "image", "uploads/../config.properties")));
                check("traversalRejected", alice.waitAck("a10").code, 1009);

                alice.send(req("a11", "CHAT_SEND", imageMessage(
                        sessionB.userId(), null, "image", "uploads/202612/not-exists.png")));
                check("missingMediaRejected", alice.waitAck("a11").code, 1009);

                alice.send(req("a12", "CHAT_SEND", imageMessage(
                        sessionB.userId(), null, "voice", path)));
                check("voiceTypeMismatch", alice.waitAck("a12").code, 1009);

                // 表情：无媒体文件，content 即表情
                JsonObject sticker = new JsonObject();
                sticker.addProperty("toUserId", sessionB.userId());
                sticker.addProperty("kind", "sticker");
                sticker.addProperty("content", "😀");
                alice.send(req("a13", "CHAT_SEND", sticker));
                Envelope stickerAck = alice.waitAck("a13");
                check("stickerSend", stickerAck.code, 0);
                check("stickerKind", stickerAck.data.getAsJsonObject("message")
                        .get("kind").getAsString(), "sticker");
                JsonObject stickerEvent = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("stickerEvent", stickerEvent.get("content").getAsString(), "😀");

                // 语音：必须带合法时长
                byte[] voice = wav(1200);
                String voicePath = upload(alice, "a14", voice, "voice.wav", "audio/wav");
                JsonObject voiceMessage = imageMessage(sessionB.userId(), null, "voice", voicePath);
                voiceMessage.addProperty("durationMs", 1200);
                alice.send(req("a15", "CHAT_SEND", voiceMessage));
                Envelope voiceAck = alice.waitAck("a15");
                check("voiceSend", voiceAck.code, 0);
                check("voiceDuration", voiceAck.data.getAsJsonObject("message")
                        .get("durationMs").getAsInt(), 1200);

                JsonObject badVoice = imageMessage(sessionB.userId(), null, "voice", voicePath);
                badVoice.addProperty("durationMs", 0);
                alice.send(req("a16", "CHAT_SEND", badVoice));
                check("voiceBadDuration", alice.waitAck("a16").code, 1003);

                JsonObject voiceEvent = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("voiceEventKind", voiceEvent.get("kind").getAsString(), "voice");
                check("voiceEventPath", voiceEvent.get("mediaPath").getAsString(), voicePath);

                // 群媒体：匿名群内图片同样不能暴露 senderId
                JsonObject create = new JsonObject();
                create.addProperty("name", "媒体群" + suffix);
                alice.send(req("a17", "GROUP_CREATE", create));
                long groupId = alice.waitAck("a17").data.getAsJsonObject("group").get("id").getAsLong();

                JsonObject invite = new JsonObject();
                invite.addProperty("groupId", groupId);
                invite.addProperty("userId", sessionB.userId());
                alice.send(req("a18", "GROUP_INVITE", invite));
                check("invite", alice.waitAck("a18").code, 0);
                bob.waitEvent("GROUP_INVITE");

                JsonObject toggle = new JsonObject();
                toggle.addProperty("groupId", groupId);
                toggle.addProperty("enabled", true);
                alice.send(req("a19", "ANON_TOGGLE", toggle));
                check("anonOn", alice.waitAck("a19").code, 0);
                bob.waitEvent("ANON_STATE");

                alice.send(req("a20", "CHAT_SEND", imageMessage(null, groupId, "doodle", path)));
                check("groupDoodleSend", alice.waitAck("a20").code, 0);
                JsonObject groupEvent = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("groupDoodleKind", groupEvent.get("kind").getAsString(), "doodle");
                check("groupDoodlePath", groupEvent.get("mediaPath").getAsString()
                        .startsWith("anon/"), true);
                check("groupAnonNoSender", groupEvent.has("senderId"), false);

                // 非好友不能借媒体消息绕过好友校验
                try (Client carol = new Client()) {
                    carol.send(req("c1", "REGISTER", account(nameC, TEST_PASSWORD, "Carol")));
                    check("registerCarol", carol.waitAck("c1").code, 0);
                    Session sessionC = login(carol, nameC, TEST_PASSWORD, "c2");
                    check("carolNoFriend", sessionC.userId() > 0, true);
                    check("strangerCannotRead", httpGet(sessionC.token(), path).status(), 404);
                    carol.send(req("c3", "CHAT_SEND", imageMessage(sessionA.userId(), null, "image", path)));
                    check("nonFriendMediaRejected", carol.waitAck("c3").code, 1006);
                }

                // 撤回后附件不可再下载（用独立文件，避免与其他消息共用同一路径）
                byte[] recallBytes = png();
                String recallPath = upload(alice, "a34", recallBytes, "recall.png", "image/png");
                alice.send(req("a35", "CHAT_SEND",
                        imageMessage(sessionB.userId(), null, "image", recallPath)));
                Envelope recallSent = alice.waitAck("a35");
                check("recallImageSend", recallSent.code, 0);
                bob.waitEvent("CHAT_NEW");
                check("recallImageReadable", httpGet(sessionB.token(), recallPath).status(), 200);
                JsonObject recallImage = new JsonObject();
                recallImage.addProperty("messageId", recallSent.data.getAsJsonObject("message")
                        .get("id").getAsLong());
                alice.send(req("a30", "CHAT_RECALL", recallImage));
                check("recallImage", alice.waitAck("a30").code, 0);
                check("recalledMediaBlocked", httpGet(sessionB.token(), recallPath).status(), 404);

                // 删好友后旧附件也不可下载
                byte[] image2 = png();
                String path2 = upload(alice, "a31", image2, "second.png", "image/png");
                alice.send(req("a32", "CHAT_SEND", imageMessage(sessionB.userId(), null, "image", path2)));
                check("secondImageSend", alice.waitAck("a32").code, 0);
                bob.waitEvent("CHAT_NEW");
                check("secondImageReadable", httpGet(sessionB.token(), path2).status(), 200);
                JsonObject removeFriend = new JsonObject();
                removeFriend.addProperty("friendId", sessionB.userId());
                alice.send(req("a33", "FRIEND_DELETE", removeFriend));
                check("deleteFriendForMedia", alice.waitAck("a33").code, 0);
                bob.waitEvent("FRIEND_REMOVE");
                check("deletedFriendMediaBlocked", httpGet(sessionB.token(), path2).status(), 404);
            }
        }
        System.out.println("M4_ALL_PASS");
    }
}

