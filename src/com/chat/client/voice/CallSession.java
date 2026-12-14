package com.chat.client.voice;

import com.chat.common.voice.VoicePacket;
import java.io.Closeable;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

/**
 * 桌面端语音会话：麦克风 20ms 一帧发往中继，收到对端帧直接写扬声器。
 * 构造时立即绑定 UDP 端口以便把端口号告诉服务端，start 之后才开始采音放音。
 */
public final class CallSession implements Closeable {

    private static final AudioFormat FORMAT = new AudioFormat(16_000f, 16, 1, true, false);

    private final DatagramSocket udp;
    private volatile boolean running;
    private volatile boolean muted;
    private volatile long callId;
    private volatile SocketAddress relay;
    private TargetDataLine mic;
    private SourceDataLine speaker;

    public CallSession() throws SocketException {
        udp = new DatagramSocket();
        udp.setSoTimeout(300);
    }

    public int localPort() {
        return udp.getLocalPort();
    }

    public void start(String host, int port, long callId) throws Exception {
        this.callId = callId;
        this.relay = new InetSocketAddress(host, port);

        DataLine.Info micInfo = new DataLine.Info(TargetDataLine.class, FORMAT);
        if (!AudioSystem.isLineSupported(micInfo)) {
            throw new IllegalStateException("没有可用的麦克风");
        }
        mic = (TargetDataLine) AudioSystem.getLine(micInfo);
        mic.open(FORMAT);
        mic.start();

        DataLine.Info speakerInfo = new DataLine.Info(SourceDataLine.class, FORMAT);
        if (!AudioSystem.isLineSupported(speakerInfo)) {
            throw new IllegalStateException("没有可用的扬声器");
        }
        speaker = (SourceDataLine) AudioSystem.getLine(speakerInfo);
        speaker.open(FORMAT);
        speaker.start();

        running = true;
        Thread capture = new Thread(this::captureLoop, "call-mic");
        capture.setDaemon(true);
        capture.start();
        Thread play = new Thread(this::playLoop, "call-speaker");
        play.setDaemon(true);
        play.start();
    }

    public void setMuted(boolean muted) {
        this.muted = muted;
    }

    private void captureLoop() {
        byte[] buffer = new byte[VoicePacket.FRAME_BYTES];
        while (running) {
            int read = mic.read(buffer, 0, buffer.length);
            if (read <= 0 || muted) {
                continue;
            }
            byte[] packet = VoicePacket.encode(callId, buffer, read);
            try {
                udp.send(new DatagramPacket(packet, packet.length, relay));
            } catch (Exception e) {
                if (running) {
                    System.err.println("[CALL] 发送音频失败: " + e.getMessage());
                }
            }
        }
    }

    private void playLoop() {
        byte[] buffer = new byte[VoicePacket.PACKET_BYTES + 128];
        while (running) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                udp.receive(packet);
            } catch (SocketTimeoutException e) {
                continue;
            } catch (Exception e) {
                if (running) {
                    System.err.println("[CALL] 接收音频失败: " + e.getMessage());
                }
                continue;
            }
            int length = packet.getLength();
            if (length <= VoicePacket.HEADER_BYTES) {
                continue;
            }
            if (VoicePacket.callId(packet.getData(), packet.getOffset()) != callId) {
                continue;
            }
            speaker.write(packet.getData(),
                    packet.getOffset() + VoicePacket.HEADER_BYTES,
                    length - VoicePacket.HEADER_BYTES);
        }
    }

    @Override
    public void close() {
        running = false;
        if (mic != null) {
            try {
                mic.stop();
                mic.close();
            } catch (Exception ignored) {
                // 设备已释放
            }
        }
        if (speaker != null) {
            try {
                speaker.stop();
                speaker.close();
            } catch (Exception ignored) {
                // 设备已释放
            }
        }
        udp.close();
    }
}
