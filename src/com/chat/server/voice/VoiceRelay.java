package com.chat.server.voice;

import com.chat.common.voice.VoicePacket;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UDP 语音中继：按 callId 在两个已登记端点之间转发 20ms 音频帧。
 * 只转发来自登记地址的数据，避免被陌生来源当跳板。
 */
public final class VoiceRelay {

    private final DatagramSocket socket;
    private final Map<Long, Room> rooms = new ConcurrentHashMap<>();
    private volatile boolean running = true;

    public VoiceRelay(int port) throws SocketException {
        socket = new DatagramSocket(port);
        Thread thread = new Thread(this::loop, "voice-relay");
        thread.setDaemon(true);
        thread.start();
    }

    public int port() {
        return socket.getLocalPort();
    }

    public void register(long callId, SocketAddress caller, SocketAddress callee) {
        rooms.put(callId, new Room(caller, callee));
    }

    public void remove(long callId) {
        rooms.remove(callId);
    }

    public void stop() {
        running = false;
        socket.close();
    }

    private void loop() {
        byte[] buffer = new byte[VoicePacket.PACKET_BYTES + 256];
        while (running) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                if (running) {
                    System.err.println("[VOICE] 接收失败: " + e.getMessage());
                }
                continue;
            }
            if (packet.getLength() <= VoicePacket.HEADER_BYTES) {
                continue;
            }
            long callId = VoicePacket.callId(packet.getData(), packet.getOffset());
            Room room = rooms.get(callId);
            if (room == null) {
                continue;
            }
            SocketAddress target = room.targetFor(packet.getSocketAddress());
            if (target == null) {
                continue;
            }
            try {
                socket.send(new DatagramPacket(packet.getData(), packet.getOffset(),
                        packet.getLength(), target));
            } catch (IOException e) {
                System.err.println("[VOICE] 转发失败: " + e.getMessage());
            }
        }
    }

    private record Room(SocketAddress caller, SocketAddress callee) {
        private SocketAddress targetFor(SocketAddress from) {
            if (from.equals(caller)) {
                return callee;
            }
            if (from.equals(callee)) {
                return caller;
            }
            return null;
        }
    }
}
