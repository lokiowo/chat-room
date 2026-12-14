import com.chat.client.core.ChatClient;
import com.chat.common.protocol.Envelope;
import com.google.gson.JsonObject;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** M8 断线重连测试：登录后等待服务端重启，客户端应自动重连并继续可用。 */
public class ReconnectTest {
    private static final String TEST_PASSWORD = java.util.UUID.randomUUID().toString();

    static void check(String name, Object actual, Object expected) {
        boolean ok = String.valueOf(actual).equals(String.valueOf(expected));
        System.out.println((ok ? "PASS " : "FAIL ") + name + " actual=" + actual + " expected=" + expected);
        if (!ok) {
            throw new IllegalStateException("断言失败: " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        ChatClient client = new ChatClient("127.0.0.1", 19000);
        client.start();
        String username = "reconnect_" + TEST_PASSWORD.substring(0, 8);
        String password = TEST_PASSWORD;

        JsonObject register = new JsonObject();
        register.addProperty("username", username);
        register.addProperty("password", password);
        register.addProperty("nickname", "重连演示");
        try {
            client.request("REGISTER", register);
        } catch (Exception ignored) {
            // 已注册过
        }

        JsonObject login = new JsonObject();
        login.addProperty("username", username);
        login.addProperty("password", password);
        Envelope response = client.request("LOGIN", login);
        check("login", response.code, 0);
        client.setToken(response.data.get("token").getAsString());
        client.setCredentials(username, password);

        CountDownLatch reconnected = new CountDownLatch(1);
        client.setReconnectHandler(reconnected::countDown);
        System.out.println("READY_WAIT_FOR_RESTART");

        if (!reconnected.await(60, TimeUnit.SECONDS)) {
            System.out.println("FAIL reconnectTimeout");
            System.exit(1);
        }
        System.out.println("RECONNECTED");

        Envelope friends = client.request("FRIEND_LIST", new JsonObject());
        check("friendListAfterReconnect", friends.code, 0);
        client.close();
        System.out.println("RECONNECT_PASS");
    }
}

