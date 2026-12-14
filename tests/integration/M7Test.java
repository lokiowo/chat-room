import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import com.chat.common.voice.VoicePacket;
import com.google.gson.JsonObject;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Arrays;

/** M7 冒烟测试：呼叫信令、UDP 中继双向转发、陌生人丢弃、挂断清理、非好友与非法端口。 */
public class M7Test {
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

    static byte[] pattern(int seed) {
        byte[] data = new byte[VoicePacket.FRAME_BYTES];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (seed + i);
        }
        return data;
    }

    static void sendVoice(DatagramSocket socket, long callId, byte[] pcm) throws Exception {
        byte[] packet = VoicePacket.encode(callId, pcm, pcm.length);
        socket.send(new DatagramPacket(packet, packet.length,
                InetAddress.getByName("127.0.0.1"), 19001));
    }

    static byte[] receiveVoice(DatagramSocket socket, long callId, int timeoutMs) throws Exception {
        socket.setSoTimeout(timeoutMs);
        byte[] buffer = new byte[VoicePacket.PACKET_BYTES + 64];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
            socket.receive(packet);
        } catch (SocketTimeoutException e) {
            return null;
        }
        if (packet.getLength() <= VoicePacket.HEADER_BYTES
                || VoicePacket.callId(packet.getData(), packet.getOffset()) != callId) {
            return null;
        }
        return Arrays.copyOfRange(packet.getData(),
                packet.getOffset() + VoicePacket.HEADER_BYTES, packet.getLength());
    }

    public static void main(String[] args) throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 1_000_000_000L);
        String nameA = "m7a_" + suffix;
        String nameB = "m7b_" + suffix;
        String nameC = "m7c_" + suffix;

        try (Client alice = new Client();
             DatagramSocket udpA = new DatagramSocket()) {
            alice.send(req("a1", "REGISTER", account(nameA, TEST_PASSWORD, "通话A")));
            check("registerA", alice.waitAck("a1").code, 0);
            long idA = login(alice, nameA, TEST_PASSWORD, "a2");

            try (Client bob = new Client();
                 DatagramSocket udpB = new DatagramSocket()) {
                bob.send(req("b1", "REGISTER", account(nameB, TEST_PASSWORD, "通话B")));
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

                // 非好友与非法端口
                try (Client carol = new Client()) {
                    carol.send(req("c1", "REGISTER", account(nameC, TEST_PASSWORD, "通话C")));
                    check("registerC", carol.waitAck("c1").code, 0);
                    long idC = login(carol, nameC, TEST_PASSWORD, "c2");
                    JsonObject inviteC = new JsonObject();
                    inviteC.addProperty("toUserId", idC);
                    inviteC.addProperty("udpPort", udpA.getLocalPort());
                    alice.send(req("a4", "CALL_INVITE", inviteC));
                    check("nonFriendCall", alice.waitAck("a4").code, 1006);
                }

                JsonObject badPort = new JsonObject();
                badPort.addProperty("toUserId", idB);
                badPort.addProperty("udpPort", 80);
                alice.send(req("a5", "CALL_INVITE", badPort));
                check("badPort", alice.waitAck("a5").code, 1003);

                // 正常呼叫
                JsonObject invite = new JsonObject();
                invite.addProperty("toUserId", idB);
                invite.addProperty("udpPort", udpA.getLocalPort());
                alice.send(req("a6", "CALL_INVITE", invite));
                Envelope invited = alice.waitAck("a6");
                check("invite", invited.code, 0);
                long callId = invited.data.get("callId").getAsLong();
                JsonObject incoming = bob.waitEvent("CALL_INVITE").data;
                check("calleeCallId", incoming.get("callId").getAsLong(), callId);
                check("callerName", incoming.get("fromName").getAsString(), "通话A");

                JsonObject accept = new JsonObject();
                accept.addProperty("callId", callId);
                accept.addProperty("udpPort", udpB.getLocalPort());
                bob.send(req("b4", "CALL_ACCEPT", accept));
                check("accept", bob.waitAck("b4").code, 0);
                JsonObject started = alice.waitEvent("CALL_ACCEPTED").data;
                check("callerId", started.get("callerId").getAsLong(), idA);
                check("calleeId", started.get("calleeId").getAsLong(), idB);

                // 双向转发
                byte[] fromA = pattern(11);
                sendVoice(udpA, callId, fromA);
                byte[] atB = receiveVoice(udpB, callId, 3000);
                check("relayAtoB", atB != null && Arrays.equals(atB, fromA), true);

                byte[] fromB = pattern(77);
                sendVoice(udpB, callId, fromB);
                byte[] atA = receiveVoice(udpA, callId, 3000);
                check("relayBtoA", atA != null && Arrays.equals(atA, fromB), true);

                // 未登记来源的包必须被丢弃
                try (DatagramSocket stranger = new DatagramSocket()) {
                    sendVoice(stranger, callId, pattern(33));
                }
                check("strangerDropped", receiveVoice(udpB, callId, 600), null);

                // 挂断后中继立即失效
                JsonObject hangup = new JsonObject();
                hangup.addProperty("callId", callId);
                alice.send(req("a7", "CALL_HANGUP", hangup));
                check("hangup", alice.waitAck("a7").code, 0);
                JsonObject ended = bob.waitEvent("CALL_END").data;
                check("endReason", ended.get("reason").getAsString(), "hangup");

                sendVoice(udpA, callId, fromA);
                check("relayClosed", receiveVoice(udpB, callId, 600), null);
            }
        }
        System.out.println("M7_ALL_PASS");
    }
}

