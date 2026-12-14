package com.chat.client.core;

import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.Frame;
import com.chat.common.util.Config;
import com.chat.common.util.Json;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

/**
 * 客户端 TCP 连接。M1 阶段只做一问一答。
 */
public final class Connection implements Closeable {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    public Connection() throws IOException {
        this("127.0.0.1", Config.getInt("tcp.port", 9000));
    }

    public Connection(String host, int port) throws IOException {
        socket = new Socket(host, port);
        socket.setSoTimeout(10_000);
        in = socket.getInputStream();
        out = socket.getOutputStream();
    }

    public Envelope request(Envelope envelope) throws IOException {
        Frame.json(Json.toJson(envelope)).writeTo(out);
        Frame frame = Frame.readFrom(in);
        if (frame == null) {
            throw new IOException("服务端已断开连接");
        }
        return Json.fromJson(frame.text(), Envelope.class);
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
