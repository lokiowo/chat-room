package com.chat.server;

import com.chat.common.util.Config;
import com.chat.server.db.Db;
import com.chat.server.game.GameService;
import com.chat.server.http.WebServer;
import com.chat.server.media.MediaStore;
import com.chat.server.net.ChannelRegistry;
import com.chat.server.net.TcpServer;
import com.chat.server.service.AuthService;
import com.chat.server.service.FriendService;
import com.chat.server.service.GroupService;
import com.chat.server.service.MessageService;
import com.chat.server.service.ProfileService;
import com.chat.server.voice.CallService;
import com.chat.server.voice.VoiceRelay;
import java.io.IOException;

/**
 * 服务端启动入口：HTTP 8080 给网页，TCP 9000 给桌面客户端。
 * 任一端口绑定失败都以退出码 1 结束，不留下半启动状态。
 */
public final class ServerMain {

    public static void main(String[] args) throws Exception {
        Config.load();
        Db.init();

        int httpPort = Config.getInt("http.port", 8080);
        int tcpPort = Config.getInt("tcp.port", 9000);
        int udpPort = Config.getInt("udp.port", 9001);

        ChannelRegistry registry = new ChannelRegistry();
        MediaStore mediaStore = new MediaStore();
        AuthService authService = new AuthService();
        FriendService friendService = new FriendService(registry);
        MessageService messageService = new MessageService(registry, mediaStore);
        GroupService groupService = new GroupService(registry);
        GameService gameService = new GameService(registry);
        ProfileService profileService = new ProfileService(mediaStore);

        WebServer webServer = null;
        TcpServer tcpServer = null;
        VoiceRelay voiceRelay = null;
        try {
            voiceRelay = new VoiceRelay(udpPort);
            CallService callService = new CallService(registry, voiceRelay);
            webServer = new WebServer(httpPort, authService, mediaStore, registry,
                    friendService, messageService, groupService, profileService, gameService);
            tcpServer = new TcpServer(tcpPort, authService, friendService, messageService,
                    groupService, registry, mediaStore, gameService, callService, profileService);
        } catch (IOException e) {
            System.err.println("[SERVER] 端口绑定失败: " + e.getMessage());
            if (webServer != null) {
                webServer.stop();
            }
            if (voiceRelay != null) {
                voiceRelay.stop();
            }
            System.exit(1);
            return;
        }

        webServer.start();
        tcpServer.start();
        System.out.println("[HTTP] 监听 " + httpPort + "，健康检查 /health");
        System.out.println("[VOICE] UDP 中继监听 " + udpPort);

        WebServer finalWeb = webServer;
        TcpServer finalTcp = tcpServer;
        VoiceRelay finalVoice = voiceRelay;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            finalTcp.stop();
            finalWeb.stop();
            finalVoice.stop();
            System.out.println("[SERVER] 已停止");
        }));
    }
}
