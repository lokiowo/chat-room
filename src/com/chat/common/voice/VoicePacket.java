package com.chat.common.voice;

/**
 * 语音 UDP 包：[8 字节大端 callId][20ms PCM，640 字节]。
 * 服务端只认 callId 转发，不解析音频内容。
 */
public final class VoicePacket {

    public static final int HEADER_BYTES = 8;
    public static final int FRAME_BYTES = 640;
    public static final int PACKET_BYTES = HEADER_BYTES + FRAME_BYTES;

    private VoicePacket() {
    }

    public static byte[] encode(long callId, byte[] pcm, int length) {
        byte[] packet = new byte[HEADER_BYTES + length];
        writeLong(packet, 0, callId);
        System.arraycopy(pcm, 0, packet, HEADER_BYTES, length);
        return packet;
    }

    public static long callId(byte[] data, int offset) {
        return ((long) (data[offset] & 0xFF) << 56)
                | ((long) (data[offset + 1] & 0xFF) << 48)
                | ((long) (data[offset + 2] & 0xFF) << 40)
                | ((long) (data[offset + 3] & 0xFF) << 32)
                | ((long) (data[offset + 4] & 0xFF) << 24)
                | ((long) (data[offset + 5] & 0xFF) << 16)
                | ((long) (data[offset + 6] & 0xFF) << 8)
                | (data[offset + 7] & 0xFF);
    }

    private static void writeLong(byte[] target, int offset, long value) {
        target[offset] = (byte) (value >>> 56);
        target[offset + 1] = (byte) (value >>> 48);
        target[offset + 2] = (byte) (value >>> 40);
        target[offset + 3] = (byte) (value >>> 32);
        target[offset + 4] = (byte) (value >>> 24);
        target[offset + 5] = (byte) (value >>> 16);
        target[offset + 6] = (byte) (value >>> 8);
        target[offset + 7] = (byte) value;
    }
}
