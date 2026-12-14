import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.google.gson.JsonObject;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/** M6 冒烟测试：邀请、接受、轮次校验、占位、五连判胜、认输、拒绝、非好友。 */
public class M6Test {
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

    static JsonObject gameData(long gameId) {
        JsonObject data = new JsonObject();
        data.addProperty("gameId", gameId);
        return data;
    }

    static JsonObject moveData(long gameId, int x, int y) {
        JsonObject data = gameData(gameId);
        data.addProperty("x", x);
        data.addProperty("y", y);
        return data;
    }

    static void move(Client client, String tag, long gameId, int x, int y) throws Exception {
        client.send(req(tag, "GAME_MOVE", moveData(gameId, x, y)));
        check(tag, client.waitAck(tag).code, 0);
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String nameA = "m6a_" + suffix;
        String nameB = "m6b_" + suffix;
        String nameC = "m6c_" + suffix;

        try (Client alice = new Client()) {
            alice.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "棋手A")));
            check("registerA", alice.waitAck("a1").code, 0);
            long idA = login(alice, nameA, TEST_PASSWORD, "a2");

            try (Client bob = new Client()) {
                bob.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "棋手B")));
                check("registerB", bob.waitAck("b1").code, 0);
                long idB = login(bob, nameB, TEST_PASSWORD, "b2");

                JsonObject friendRequest = new JsonObject();
                friendRequest.addProperty("toUserId", idB);
                alice.send(req("a3", "FRIEND_REQUEST", friendRequest));
                check("friendRequest", alice.waitAck("a3").code, 0);
                bob.waitEvent("FRIEND_REQUEST");
                JsonObject handle = new JsonObject();
                handle.addProperty("fromUserId", idA);
                handle.addProperty("accept", true);
                bob.send(req("b3", "FRIEND_HANDLE", handle));
                check("friendHandle", bob.waitAck("b3").code, 0);

                // 非好友不能邀请
                try (Client carol = new Client()) {
                    carol.send(req("c1", "REGISTER", account(nameC, TEST_PASSWORD, "棋手C")));
                    check("registerC", carol.waitAck("c1").code, 0);
                    long idC = login(carol, nameC, TEST_PASSWORD, "c2");
                    JsonObject inviteC = new JsonObject();
                    inviteC.addProperty("toUserId", idC);
                    alice.send(req("a4", "GAME_INVITE", inviteC));
                    check("nonFriendInvite", alice.waitAck("a4").code, 1006);
                }

                // 邀请、拒绝，再邀请、接受
                JsonObject invite = new JsonObject();
                invite.addProperty("toUserId", idB);
                alice.send(req("a5", "GAME_INVITE", invite));
                Envelope invited = alice.waitAck("a5");
                check("invite", invited.code, 0);
                long firstGame = invited.data.get("gameId").getAsLong();

                JsonObject incoming = bob.waitEvent("GAME_INVITE").data;
                check("inviteeGotGameId", incoming.get("gameId").getAsLong(), firstGame);
                check("inviteSenderName", incoming.get("fromName").getAsString(), "棋手A");
                check("boardSize", incoming.get("size").getAsInt(), 15);

                bob.send(req("b4", "GAME_DECLINE", gameData(firstGame)));
                check("decline", bob.waitAck("b4").code, 0);
                check("declineEvent", alice.waitEvent("GAME_DECLINE").data.get("event").getAsString(),
                        "GAME_DECLINE");
                bob.send(req("b5", "GAME_ACCEPT", gameData(firstGame)));
                check("acceptAfterDecline", bob.waitAck("b5").code, 1007);

                alice.send(req("a6", "GAME_INVITE", invite));
                long gameId = alice.waitAck("a6").data.get("gameId").getAsLong();
                bob.waitEvent("GAME_INVITE");
                bob.send(req("b6", "GAME_ACCEPT", gameData(gameId)));
                check("accept", bob.waitAck("b6").code, 0);

                JsonObject start = alice.waitEvent("GAME_START").data;
                check("blackIsInviter", start.get("blackUserId").getAsLong(), idA);
                check("whiteIsInvitee", start.get("whiteUserId").getAsLong(), idB);
                check("firstTurn", start.get("nextUserId").getAsLong(), idA);

                // 白方抢先落子被拒
                bob.send(req("b7", "GAME_MOVE", moveData(gameId, 7, 7)));
                check("whiteCannotMoveFirst", bob.waitAck("b7").code, 1003);

                // 黑方五连：A(0..4, 0)，B(0..4, 1)
                move(alice, "a7", gameId, 0, 0);
                check("bobSeesMove", bob.waitEvent("GAME_MOVE").data.get("x").getAsInt(), 0);

                bob.send(req("b8", "GAME_MOVE", moveData(gameId, 0, 0)));
                check("occupiedRejected", bob.waitAck("b8").code, 1003);

                move(bob, "b9", gameId, 0, 1);
                check("aliceSeesMove", alice.waitEvent("GAME_MOVE").data.get("userId").getAsLong(), idB);

                move(alice, "a8", gameId, 1, 0);
                bob.waitEvent("GAME_MOVE");
                move(bob, "b10", gameId, 1, 1);
                alice.waitEvent("GAME_MOVE");
                move(alice, "a9", gameId, 2, 0);
                bob.waitEvent("GAME_MOVE");
                move(bob, "b11", gameId, 2, 1);
                alice.waitEvent("GAME_MOVE");
                move(alice, "a10", gameId, 3, 0);
                bob.waitEvent("GAME_MOVE");
                move(bob, "b12", gameId, 3, 1);
                alice.waitEvent("GAME_MOVE");

                alice.send(req("a11", "GAME_MOVE", moveData(gameId, 4, 0)));
                check("winningMove", alice.waitAck("a11").code, 0);
                JsonObject end = bob.waitEvent("GAME_END").data;
                check("winner", end.get("winnerId").getAsLong(), idA);
                check("winReason", end.get("reason").getAsString(), "win");

                // 结束后落子被拒
                bob.send(req("b14", "GAME_MOVE", moveData(gameId, 6, 6)));
                check("moveAfterEnd", bob.waitAck("b14").code, 1007);

                // 第二局：越界、认输
                alice.send(req("a12", "GAME_INVITE", invite));
                long resignGame = alice.waitAck("a12").data.get("gameId").getAsLong();
                bob.waitEvent("GAME_INVITE");
                bob.send(req("b15", "GAME_ACCEPT", gameData(resignGame)));
                check("acceptSecond", bob.waitAck("b15").code, 0);
                alice.waitEvent("GAME_START");

                alice.send(req("a13", "GAME_MOVE", moveData(resignGame, 15, 0)));
                check("outOfRange", alice.waitAck("a13").code, 1003);

                bob.send(req("b16", "GAME_RESIGN", gameData(resignGame)));
                check("resign", bob.waitAck("b16").code, 0);
                JsonObject resignEnd = alice.waitEvent("GAME_END").data;
                check("resignWinner", resignEnd.get("winnerId").getAsLong(), idA);
                check("resignReason", resignEnd.get("reason").getAsString(), "resign");
            }
        }
        System.out.println("M6_ALL_PASS");
    }
}

