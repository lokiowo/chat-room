import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/** 同账号重复登录：旧连接必须收到 KICKED 并被关闭，新连接继续可用。 */
public class KickTest {
    private static final String TEST_PASSWORD = java.util.UUID.randomUUID().toString();

    static final class Client implements AutoCloseable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;

        Client() throws IOException {
            socket = new Socket("127.0.0.1", 19000);
            socket.setSoTimeout(10_000);
            in = socket.getInputStream();
            out = socket.getOutputStream();
        }

        void send(Envelope env) throws IOException {
            synchronized (out) {
                Frame.json(Json.toJson(env)).writeTo(out);
            }
        }

        Envelope read() throws IOException {
            Frame frame = Frame.readFrom(in);
            return frame == null ? null : Json.fromJson(frame.text(), Envelope.class);
        }

        Envelope wait(String id) throws IOException {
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

    static void check(String name, Object actual, Object expected) {
        boolean ok = String.valueOf(actual).equals(String.valueOf(expected));
        System.out.println((ok ? "PASS " : "FAIL ") + name + " actual=" + actual + " expected=" + expected);
        if (!ok) {
            throw new IllegalStateException("断言失败: " + name);
        }
    }

    static JsonObject loginData() {
        JsonObject data = new JsonObject();
        data.addProperty("username", "kick_" + TEST_PASSWORD.substring(0, 8));
        data.addProperty("password", TEST_PASSWORD);
        return data;
    }

    public static void main(String[] args) throws Exception {
        try (Client first = new Client()) {
            JsonObject register = loginData();
            register.addProperty("nickname", "互踢演示");
            first.send(req("r1", "REGISTER", register));
            first.read();

            first.send(req("l1", "LOGIN", loginData()));
            check("firstLogin", first.wait("l1").code, 0);

            try (Client second = new Client()) {
                second.send(req("l2", "LOGIN", loginData()));
                check("secondLogin", second.wait("l2").code, 0);

                Envelope kicked = first.waitEvent("KICKED");
                check("oldGetsKicked", kicked == null ? "null"
                        : kicked.data.get("event").getAsString(), "KICKED");

                JsonObject empty = new JsonObject();
                second.send(req("f1", "FRIEND_LIST", empty));
                check("newStillWorks", second.wait("f1").code, 0);
            }
        }
        System.out.println("KICK_ALL_PASS");
    }
}

