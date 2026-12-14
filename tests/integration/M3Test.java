import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/** M3 冒烟测试：建群、邀请、群消息、匿名开关、换身份、群历史权限。 */
public class M3Test {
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
            for (int i = 0; i < 25; i++) {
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
            for (int i = 0; i < 25; i++) {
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

    static long login(Client client, String username, String password, String tag) throws Exception {
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", password);
        client.send(req(tag, "LOGIN", data));
        Envelope response = client.waitAck(tag);
        check(tag, response.code, 0);
        return response.data.get("userId").getAsLong();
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
        String nameA = "m3a_" + suffix;
        String nameB = "m3b_" + suffix;
        String nameE = "m3e_" + suffix;
        long groupId = 0;
        try (Client alice = new Client()) {
            alice.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "Alice")));
            check("registerAlice", alice.read().code, 0);
            long userA = login(alice, nameA, TEST_PASSWORD, "a2");

            try (Client bob = new Client()) {
                bob.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "Bob")));
                check("registerBob", bob.read().code, 0);
                long userB = login(bob, nameB, TEST_PASSWORD, "b2");

                JsonObject create = new JsonObject();
                create.addProperty("name", "摸鱼群");
                alice.send(req("a3", "GROUP_CREATE", create));
                Envelope created = alice.waitAck("a3");
                check("createGroup", created.code, 0);
                groupId = created.data.getAsJsonObject("group").get("id").getAsLong();

                JsonObject invite = new JsonObject();
                invite.addProperty("groupId", groupId);
                invite.addProperty("userId", userB);
                alice.send(req("a4", "GROUP_INVITE", invite));
                check("invite", alice.waitAck("a4").code, 0);
                check("inviteEvent", bob.waitEvent("GROUP_INVITE").data.get("event").getAsString(),
                        "GROUP_INVITE");

                alice.send(req("a5", "CHAT_SEND", groupMessage(groupId, "real message")));
                check("groupSend", alice.waitAck("a5").code, 0);
                JsonObject first = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("realName", first.get("displayName").getAsString(), "Alice");

                JsonObject toggleOn = new JsonObject();
                toggleOn.addProperty("groupId", groupId);
                toggleOn.addProperty("enabled", true);
                alice.send(req("a6", "ANON_TOGGLE", toggleOn));
                check("anonOn", alice.waitAck("a6").code, 0);
                check("anonOnEvent", bob.waitEvent("ANON_STATE").data.get("enabled").getAsBoolean(), true);

                alice.send(req("a7", "CHAT_SEND", groupMessage(groupId, "anonymous message")));
                check("anonSend", alice.waitAck("a7").code, 0);
                JsonObject anonFirst = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                String anonName = anonFirst.get("displayName").getAsString();
                check("anonNameFormat", anonName.contains("·"), true);
                check("anonNotRealName", anonName.equals("Alice"), false);
                check("anonHasSeed", anonFirst.has("avatarSeed"), true);
                check("anonNoSenderId", anonFirst.has("senderId"), false);
                check("anonNoIdentityId", anonFirst.has("anonIdentityId"), false);

                bob.send(req("b3", "CHAT_SEND", groupMessage(groupId, "bob anonymous")));
                check("bobSend", bob.waitAck("b3").code, 0);
                JsonObject bobAnon = alice.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("bobAnonName", bobAnon.get("displayName").getAsString().contains("·"), true);

                JsonObject reroll = new JsonObject();
                reroll.addProperty("groupId", groupId);
                alice.send(req("a8", "ANON_REROLL", reroll));
                Envelope rerolled = alice.waitAck("a8");
                check("reroll", rerolled.code, 0);
                String newName = rerolled.data.get("anonName").getAsString();

                alice.send(req("a9", "CHAT_SEND", groupMessage(groupId, "after reroll")));
                check("sendAfterReroll", alice.waitAck("a9").code, 0);
                JsonObject afterReroll = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("rerollNameUsed", afterReroll.get("displayName").getAsString(), newName);

                alice.send(req("a10", "ANON_REROLL", reroll));
                check("rerollLimit", alice.waitAck("a10").code, 1010);

                JsonObject toggleOff = new JsonObject();
                toggleOff.addProperty("groupId", groupId);
                toggleOff.addProperty("enabled", false);
                alice.send(req("a11", "ANON_TOGGLE", toggleOff));
                check("anonOff", alice.waitAck("a11").code, 0);
                check("anonOffEvent", bob.waitEvent("ANON_STATE").data.get("enabled").getAsBoolean(), false);

                alice.send(req("a12", "CHAT_SEND", groupMessage(groupId, "back to real")));
                check("sendAfterOff", alice.waitAck("a12").code, 0);
                JsonObject realAgain = bob.waitEvent("CHAT_NEW").data.getAsJsonObject("message");
                check("realNameAgain", realAgain.get("displayName").getAsString(), "Alice");

                JsonObject history = new JsonObject();
                history.addProperty("groupId", groupId);
                history.addProperty("beforeId", 0);
                bob.send(req("b4", "CHAT_HISTORY", history));
                Envelope historyEnv = bob.waitAck("b4");
                check("groupHistory", historyEnv.code, 0);
                check("historySize", historyEnv.data.getAsJsonArray("messages").size(), 5);
            }

            try (Client eve = new Client()) {
                eve.send(req("e1", "REGISTER", account(nameE, TEST_PASSWORD, "Eve")));
                check("registerEve", eve.read().code, 0);
                login(eve, nameE, TEST_PASSWORD, "e2");

                eve.send(req("e3", "CHAT_SEND", groupMessage(groupId, "intruder")));
                check("nonMemberBlocked", eve.waitAck("e3").code, 1006);
            }
        }
        System.out.println("M3_ALL_PASS");
    }

    static JsonObject groupMessage(long groupId, String content) {
        JsonObject data = new JsonObject();
        data.addProperty("scope", "group");
        data.addProperty("groupId", groupId);
        data.addProperty("content", content);
        return data;
    }
}

