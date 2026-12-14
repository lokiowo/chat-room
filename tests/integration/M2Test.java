import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/** M2 链路冒烟测试：好友申请、单聊、历史、已读、离线补发。 */
public class M2Test {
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
            Frame.json(Json.toJson(env)).writeTo(out);
        }

        Envelope read() throws IOException {
            Frame frame = Frame.readFrom(in);
            return frame == null ? null : Json.fromJson(frame.text(), Envelope.class);
        }

        Envelope waitAck(String id) throws IOException {
            for (int i = 0; i < 20; i++) {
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
            for (int i = 0; i < 20; i++) {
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

    static void check(String name, Object actual, Object expected) {
        boolean ok = String.valueOf(actual).equals(String.valueOf(expected));
        System.out.println((ok ? "PASS " : "FAIL ") + name + " actual=" + actual + " expected=" + expected);
        if (!ok) {
            throw new IllegalStateException("断言失败: " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String nameA = "m2a_" + suffix;
        String nameB = "m2b_" + suffix;
        String nameE = "m2e_" + suffix;
        long userB = 0;
        try (Client a = new Client()) {
            a.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "Alice")));
            check("registerA", a.read().code, 0);

            JsonObject loginA = new JsonObject();
            loginA.addProperty("username", nameA);
            loginA.addProperty("password", TEST_PASSWORD);
            a.send(req("a2", "LOGIN", loginA));
            Envelope loginEnvA = a.waitAck("a2");
            check("loginA", loginEnvA.code, 0);
            long userA = loginEnvA.data.get("userId").getAsLong();

            try (Client b = new Client()) {
                b.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "Bob")));
                check("registerB", b.read().code, 0);

                JsonObject loginB = new JsonObject();
                loginB.addProperty("username", nameB);
                loginB.addProperty("password", TEST_PASSWORD);
                b.send(req("b2", "LOGIN", loginB));
                Envelope loginEnvB = b.waitAck("b2");
                check("loginB", loginEnvB.code, 0);
                userB = loginEnvB.data.get("userId").getAsLong();

                JsonObject friendReq = new JsonObject();
                friendReq.addProperty("toUserId", userB);
                a.send(req("a3", "FRIEND_REQUEST", friendReq));
                check("friendRequest", a.waitAck("a3").code, 0);
                check("eventRequest", b.waitEvent("FRIEND_REQUEST").data.get("event").getAsString(),
                        "FRIEND_REQUEST");

                JsonObject handle = new JsonObject();
                handle.addProperty("fromUserId", userA);
                handle.addProperty("accept", true);
                b.send(req("b3", "FRIEND_HANDLE", handle));
                check("friendAccept", b.waitAck("b3").code, 0);
                check("eventAccept", a.waitEvent("FRIEND_ACCEPT").data.get("event").getAsString(),
                        "FRIEND_ACCEPT");

                JsonObject msg = new JsonObject();
                msg.addProperty("toUserId", userB);
                msg.addProperty("content", "first online message");
                a.send(req("a4", "CHAT_SEND", msg));
                check("sendCode", a.waitAck("a4").code, 0);
                check("received", b.waitEvent("CHAT_NEW").data.getAsJsonObject("message")
                        .get("content").getAsString(), "first online message");

                JsonObject historyReq = new JsonObject();
                historyReq.addProperty("peerId", userA);
                historyReq.addProperty("beforeId", 0);
                b.send(req("b4", "CHAT_HISTORY", historyReq));
                Envelope history = b.waitAck("b4");
                check("historyCount", history.data.getAsJsonArray("messages").size(), 1);
                String convKey = history.data.get("convKey").getAsString();
                long lastId = history.data.getAsJsonArray("messages").get(0)
                        .getAsJsonObject().get("id").getAsLong();

                JsonObject read = new JsonObject();
                read.addProperty("convKey", convKey);
                read.addProperty("lastMessageId", lastId);
                b.send(req("b5", "CHAT_READ", read));
                check("readCode", b.waitAck("b5").code, 0);
            }

            Thread.sleep(500);

            JsonObject offlineMsg = new JsonObject();
            offlineMsg.addProperty("toUserId", userB);
            offlineMsg.addProperty("content", "offline message");
            a.send(req("a5", "CHAT_SEND", offlineMsg));
            check("offlineSend", a.waitAck("a5").code, 0);

            try (Client b2 = new Client()) {
                JsonObject relogin = new JsonObject();
                relogin.addProperty("username", nameB);
                relogin.addProperty("password", TEST_PASSWORD);
                b2.send(req("b6", "LOGIN", relogin));
                check("relogin", b2.waitAck("b6").code, 0);
                check("offlineDelivered", b2.waitEvent("CHAT_NEW").data.getAsJsonObject("message")
                        .get("content").getAsString(), "offline message");
            }

            try (Client eve = new Client()) {
                eve.send(req("e1", "REGISTER", account(nameE, TEST_PASSWORD, "Eve")));
                check("registerEve", eve.read().code, 0);
                JsonObject loginEve = new JsonObject();
                loginEve.addProperty("username", nameE);
                loginEve.addProperty("password", TEST_PASSWORD);
                eve.send(req("e2", "LOGIN", loginEve));
                check("loginEve", eve.waitAck("e2").code, 0);

                JsonObject forged = new JsonObject();
                forged.addProperty("peerId", userA);
                forged.addProperty("beforeId", 0);
                eve.send(req("e3", "CHAT_HISTORY", forged));
                check("historyBlocked", eve.waitAck("e3").code, 1006);
            }
        }
        System.out.println("M2_ALL_PASS");
    }
}

