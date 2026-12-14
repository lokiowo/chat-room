package com.chat.server.net;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Json;
import java.io.IOException;
import java.net.Socket;

/**
 * TCP 连接上的推送通道。写操作加锁，避免心跳响应与推送互相打断。
 */
public final class TcpChannel implements ClientChannel {

    private final Socket socket;

    public TcpChannel(Socket socket) {
        this.socket = socket;
    }

    @Override
    public synchronized void push(Envelope envelope) {
        try {
            Frame.json(Json.toJson(envelope)).writeTo(socket.getOutputStream());
        } catch (IOException e) {
            throw new IllegalStateException("写入失败", e);
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 连接已断开
        }
    }
}
