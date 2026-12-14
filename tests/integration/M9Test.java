import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.chat.server.db.Db;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** M9 冒烟测试：群资料/退群/解散、消息撤回、删好友、个人资料。 */
public class M9Test {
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
            for (int i = 0; i < 40; i++) {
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
            for (int i = 0; i < 40; i++) {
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

    static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x8E24AA));
        g.fillRect(0, 0, 40, 40);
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

    static JsonObject privateMessage(long toId, String content) {
        JsonObject data = new JsonObject();
        data.addProperty("toUserId", toId);
        data.addProperty("content", content);
        return data;
    }

    static JsonObject groupMessage(long groupId, String content) {
        JsonObject data = new JsonObject();
        data.addProperty("scope", "group");
        data.addProperty("groupId", groupId);
        data.addProperty("content", content);
        return data;
    }

    static JsonObject idData(String key, long value) {
        JsonObject data = new JsonObject();
        data.addProperty(key, value);
        return data;
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String nameA = "m9a_" + suffix;
        String nameB = "m9b_" + suffix;
        String nameC = "m9c_" + suffix;

        try (Client alice = new Client()) {
            alice.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "甲")));
            check("registerA", alice.waitAck("a1").code, 0);
            long idA = login(alice, nameA, TEST_PASSWORD, "a2");

            try (Client bob = new Client()) {
                bob.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "乙")));
                check("registerB", bob.waitAck("b1").code, 0);
                long idB = login(bob, nameB, TEST_PASSWORD, "b2");

                try (Client carol = new Client()) {
                    carol.send(req("c1", "REGISTER", account(nameC, TEST_PASSWORD, "丙")));
                    check("registerC", carol.waitAck("c1").code, 0);
                    long idC = login(carol, nameC, TEST_PASSWORD, "c2");

                    // 好友关系 A-B
                    JsonObject request = new JsonObject();
                    request.addProperty("toUserId", idB);
                    alice.send(req("a3", "FRIEND_REQUEST", request));
                    check("friendRequest", alice.waitAck("a3").code, 0);
                    bob.waitEvent("FRIEND_REQUEST");
                    JsonObject handle = new JsonObject();
                    handle.addProperty("fromUserId", idA);
                    handle.addProperty("accept", true);
                    bob.send(req("b3", "FRIEND_HANDLE", handle));
                    check("friendHandle", bob.waitAck("b3").code, 0);

                    // 群资料
                    JsonObject create = new JsonObject();
                    create.addProperty("name", "缺口群" + suffix);
                    alice.send(req("a4", "GROUP_CREATE", create));
                    long groupId = alice.waitAck("a4").data.getAsJsonObject("group")
                            .get("id").getAsLong();
                    JsonObject invite = new JsonObject();
                    invite.addProperty("groupId", groupId);
                    invite.addProperty("userId", idB);
                    alice.send(req("a5", "GROUP_INVITE", invite));
                    check("invite", alice.waitAck("a5").code, 0);
                    bob.waitEvent("GROUP_INVITE");

                    alice.send(req("a6", "GROUP_INFO", idData("groupId", groupId)));
                    Envelope info = alice.waitAck("a6");
                    check("groupInfo", info.code, 0);
                    check("groupMemberCount", info.data.getAsJsonArray("members").size(), 2);
                    check("groupInfoName", info.data.getAsJsonObject("group")
                            .get("name").getAsString(), "缺口群" + suffix);

                    carol.send(req("c3", "GROUP_INFO", idData("groupId", groupId)));
                    check("nonMemberInfo", carol.waitAck("c3").code, 1006);

                    // 私聊撤回
                    alice.send(req("a7", "CHAT_SEND", privateMessage(idB, "这条要撤回")));
                    Envelope sent = alice.waitAck("a7");
                    check("sendForRecall", sent.code, 0);
                    long messageId = sent.data.getAsJsonObject("message").get("id").getAsLong();
                    bob.waitEvent("CHAT_NEW");

                    bob.send(req("b4", "CHAT_RECALL", idData("messageId", messageId)));
                    check("othersCannotRecall", bob.waitAck("b4").code, 1006);

                    alice.send(req("a8", "CHAT_RECALL", idData("messageId", messageId)));
                    check("recall", alice.waitAck("a8").code, 0);
                    JsonObject recallEvent = bob.waitEvent("MESSAGE_RECALL").data;
                    check("recallEventId", recallEvent.get("messageId").getAsLong(), messageId);

                    JsonObject history = new JsonObject();
                    history.addProperty("peerId", idA);
                    history.addProperty("beforeId", 0);
                    bob.send(req("b5", "CHAT_HISTORY", history));
                    JsonObject last = null;
                    for (var element : bob.waitAck("b5").data.getAsJsonArray("messages")) {
                        last = element.getAsJsonObject();
                    }
                    check("recalledFlag", last.get("recalled").getAsBoolean(), true);

                    alice.send(req("a9", "CHAT_RECALL", idData("messageId", messageId)));
                    check("recallTwice", alice.waitAck("a9").code, 1007);

                    // 超过两分钟不能撤回
                    alice.send(req("a10", "CHAT_SEND", privateMessage(idB, "过期消息")));
                    long oldId = alice.waitAck("a10").data.getAsJsonObject("message")
                            .get("id").getAsLong();
                    bob.waitEvent("CHAT_NEW");
                    try (var conn = Db.getConnection();
                         var ps = conn.prepareStatement(
                                 "UPDATE t_message SET created_at = NOW(3) - INTERVAL 3 MINUTE WHERE id = ?")) {
                        ps.setLong(1, oldId);
                        ps.executeUpdate();
                    }
                    alice.send(req("a11", "CHAT_RECALL", idData("messageId", oldId)));
                    check("recallTimeout", alice.waitAck("a11").code, 1008);

                    // 匿名群消息撤回不暴露 userId
                    JsonObject toggle = new JsonObject();
                    toggle.addProperty("groupId", groupId);
                    toggle.addProperty("enabled", true);
                    alice.send(req("a12", "ANON_TOGGLE", toggle));
                    check("anonOn", alice.waitAck("a12").code, 0);
                    bob.waitEvent("ANON_STATE");

                    alice.send(req("a13", "CHAT_SEND", groupMessage(groupId, "匿名要撤回")));
                    Envelope anonSent = alice.waitAck("a13");
                    JsonObject anonView = anonSent.data.getAsJsonObject("message");
                    check("anonMine", anonView.get("mine").getAsBoolean(), true);
                    check("anonAckNoSender", anonView.has("senderId"), false);
                    long anonId = anonView.get("id").getAsLong();
                    bob.waitEvent("CHAT_NEW");
                    alice.send(req("a14", "CHAT_RECALL", idData("messageId", anonId)));
                    check("anonRecall", alice.waitAck("a14").code, 0);
                    JsonObject anonRecall = bob.waitEvent("MESSAGE_RECALL").data;
                    check("anonRecallNoUser", anonRecall.has("userId"), false);

                    // 会话列表与未读
                    alice.send(req("a25", "CHAT_SEND", groupMessage(groupId, "群未读消息")));
                    Envelope groupSent = alice.waitAck("a25");
                    check("groupSendForUnread", groupSent.code, 0);
                    long groupMsgId = groupSent.data.getAsJsonObject("message").get("id").getAsLong();
                    bob.waitEvent("CHAT_NEW");
                    bob.send(req("b19", "CONV_LIST", new JsonObject()));
                    Envelope convList = bob.waitAck("b19");
                    check("convList", convList.code, 0);
                    int privateUnread = 0;
                    int groupUnread = 0;
                    for (var element : convList.data.getAsJsonArray("conversations")) {
                        JsonObject item = element.getAsJsonObject();
                        if ("friend".equals(item.get("kind").getAsString())
                                && item.get("id").getAsLong() == idA) {
                            privateUnread = item.get("unread").getAsInt();
                        }
                        if ("group".equals(item.get("kind").getAsString())
                                && item.get("id").getAsLong() == groupId) {
                            groupUnread = item.get("unread").getAsInt();
                        }
                    }
                    check("privateUnread", privateUnread > 0, true);
                    check("groupUnread", groupUnread > 0, true);

                    // 群已读游标
                    JsonObject groupRead = new JsonObject();
                    groupRead.addProperty("convKey", "g:" + groupId);
                    groupRead.addProperty("lastMessageId", groupMsgId);
                    bob.send(req("b22", "CHAT_READ", groupRead));
                    check("groupRead", bob.waitAck("b22").code, 0);
                    carol.send(req("c5", "CHAT_READ", groupRead));
                    check("nonMemberRead", carol.waitAck("c5").code, 1006);
                    bob.send(req("b23", "CONV_LIST", new JsonObject()));
                    int groupAfterRead = 0;
                    for (var element : bob.waitAck("b23").data.getAsJsonArray("conversations")) {
                        JsonObject item = element.getAsJsonObject();
                        if ("group".equals(item.get("kind").getAsString())
                                && item.get("id").getAsLong() == groupId) {
                            groupAfterRead = item.get("unread").getAsInt();
                        }
                    }
                    check("groupUnreadCleared", groupAfterRead, 0);

                    String convKey = Math.min(idA, idB) + ":" + Math.max(idA, idB);
                    JsonObject read = new JsonObject();
                    read.addProperty("convKey", convKey);
                    read.addProperty("lastMessageId", oldId);
                    bob.send(req("b20", "CHAT_READ", read));
                    check("read", bob.waitAck("b20").code, 0);
                    bob.send(req("b21", "CONV_LIST", new JsonObject()));
                    Envelope afterRead = bob.waitAck("b21");
                    int unreadAfter = 0;
                    for (var element : afterRead.data.getAsJsonArray("conversations")) {
                        JsonObject item = element.getAsJsonObject();
                        if ("friend".equals(item.get("kind").getAsString())
                                && item.get("id").getAsLong() == idA) {
                            unreadAfter = item.get("unread").getAsInt();
                        }
                    }
                    check("unreadCleared", unreadAfter, 0);

                    // 退群
                    bob.send(req("b6", "GROUP_QUIT", idData("groupId", groupId)));
                    check("quit", bob.waitAck("b6").code, 0);
                    bob.send(req("b7", "GROUP_INFO", idData("groupId", groupId)));
                    check("quitInfoBlocked", bob.waitAck("b7").code, 1006);
                    alice.send(req("a15", "GROUP_INFO", idData("groupId", groupId)));
                    check("memberAfterQuit", alice.waitAck("a15").data
                            .getAsJsonArray("members").size(), 1);

                    // 解散
                    bob.send(req("b8", "GROUP_DISMISS", idData("groupId", groupId)));
                    check("quitCannotDismiss", bob.waitAck("b8").code, 1006);
                    carol.send(req("c4", "GROUP_DISMISS", idData("groupId", groupId)));
                    check("nonMemberDismiss", carol.waitAck("c4").code, 1006);
                    alice.send(req("a16", "GROUP_DISMISS", idData("groupId", groupId)));
                    Envelope dismissAck = null;
                    Envelope dismissEvent = null;
                    for (int i = 0; i < 12 && (dismissAck == null || dismissEvent == null); i++) {
                        Envelope env = alice.read();
                        if (env == null) {
                            break;
                        }
                        if ("a16".equals(env.id)) {
                            dismissAck = env;
                        } else if ("EVENT".equals(env.type) && env.data != null
                                && env.data.has("event")
                                && "GROUP_DISMISS".equals(env.data.get("event").getAsString())) {
                            dismissEvent = env;
                        }
                    }
                    check("dismiss", dismissAck == null ? "null" : dismissAck.code, 0);
                    check("dismissEvent", dismissEvent.data.get("groupId").getAsLong(), groupId);

                    // 删好友
                    alice.send(req("a17", "FRIEND_DELETE", idData("friendId", idB)));
                    check("deleteFriend", alice.waitAck("a17").code, 0);
                    check("friendRemoveEvent", bob.waitEvent("FRIEND_REMOVE").data
                            .get("userId").getAsLong(), idA);
                    alice.send(req("a18", "CHAT_SEND", privateMessage(idB, "还能发吗")));
                    check("sendAfterDelete", alice.waitAck("a18").code, 1006);
                    alice.send(req("a19", "FRIEND_DELETE", idData("friendId", idB)));
                    check("deleteTwice", alice.waitAck("a19").code, 1007);

                    // 个人资料
                    String avatar = upload(alice, "a20", png(), "avatar.png", "image/png");
                    JsonObject profile = new JsonObject();
                    profile.addProperty("nickname", "甲改名了");
                    profile.addProperty("signature", "认真写代码");
                    profile.addProperty("avatarPath", avatar);
                    alice.send(req("a21", "PROFILE_UPDATE", profile));
                    Envelope updated = alice.waitAck("a21");
                    check("profileUpdate", updated.code, 0);
                    check("profileNickname", updated.data.getAsJsonObject("user")
                            .get("nickname").getAsString(), "甲改名了");
                    check("profileAvatar", updated.data.getAsJsonObject("user")
                            .get("avatarPath").getAsString().contains("/avatar-"), true);

                    JsonObject badAvatar = new JsonObject();
                    badAvatar.addProperty("avatarPath", "uploads/999/202612/none.png");
                    alice.send(req("a22", "PROFILE_UPDATE", badAvatar));
                    check("avatarOwnerCheck", alice.waitAck("a22").code, 1009);

                    JsonObject longSign = new JsonObject();
                    longSign.addProperty("signature", "x".repeat(129));
                    alice.send(req("a23", "PROFILE_UPDATE", longSign));
                    check("signatureTooLong", alice.waitAck("a23").code, 1003);

                    JsonObject emptyNick = new JsonObject();
                    emptyNick.addProperty("nickname", "   ");
                    alice.send(req("a24", "PROFILE_UPDATE", emptyNick));
                    check("nicknameBlank", alice.waitAck("a24").code, 1003);

                    // 类型错误不能静默清空资料
                    JsonObject numberNick = new JsonObject();
                    numberNick.addProperty("nickname", 123);
                    alice.send(req("a26", "PROFILE_UPDATE", numberNick));
                    check("nicknameType", alice.waitAck("a26").code, 1003);

                    JsonObject objectSign = new JsonObject();
                    objectSign.add("signature", new JsonObject());
                    alice.send(req("a27", "PROFILE_UPDATE", objectSign));
                    check("signatureType", alice.waitAck("a27").code, 1003);

                    JsonObject clearAvatar = new JsonObject();
                    clearAvatar.addProperty("avatarPath", "");
                    alice.send(req("a28", "PROFILE_UPDATE", clearAvatar));
                    Envelope cleared = alice.waitAck("a28");
                    check("avatarClear", cleared.code, 0);
                    JsonObject clearedUser = cleared.data.getAsJsonObject("user");
                    check("avatarCleared", !clearedUser.has("avatarPath")
                            || clearedUser.get("avatarPath").isJsonNull(), true);
                }
            }
        }
        System.out.println("M9_ALL_PASS");
    }
}

