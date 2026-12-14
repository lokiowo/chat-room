package com.chat.common.protocol;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * TCP 统一帧：[1 字节类型][4 字节大端长度][载荷]。
 * 0x01 为 UTF-8 JSON 信封，0x02 为媒体二进制块。
 */
public final class Frame {

    public static final int TYPE_JSON = 0x01;
    public static final int TYPE_BINARY = 0x02;
    public static final int MAX_PAYLOAD = 64 * 1024;

    private final int type;
    private final byte[] payload;

    public Frame(int type, byte[] payload) {
        if (type != TYPE_JSON && type != TYPE_BINARY) {
            throw new IllegalArgumentException("未知帧类型: " + type);
        }
        if (payload == null) {
            throw new IllegalArgumentException("帧载荷不能为 null");
        }
        if (payload.length > MAX_PAYLOAD) {
            throw new IllegalArgumentException("帧载荷超过上限: " + payload.length);
        }
        this.type = type;
        this.payload = payload;
    }

    public static Frame json(String text) {
        return new Frame(TYPE_JSON, text.getBytes(StandardCharsets.UTF_8));
    }

    public int getType() {
        return type;
    }

    public byte[] getPayload() {
        return payload;
    }

    public String text() {
        return new String(payload, StandardCharsets.UTF_8);
    }

    public void writeTo(OutputStream out) throws IOException {
        byte[] header = new byte[5];
        header[0] = (byte) type;
        header[1] = (byte) (payload.length >>> 24);
        header[2] = (byte) (payload.length >>> 16);
        header[3] = (byte) (payload.length >>> 8);
        header[4] = (byte) payload.length;
        out.write(header);
        out.write(payload);
        out.flush();
    }

    public static Frame readFrom(InputStream in) throws IOException {
        int type = in.read();
        if (type < 0) {
            return null;
        }
        if (type != TYPE_JSON && type != TYPE_BINARY) {
            throw new IOException("未知帧类型: " + type);
        }
        byte[] header = in.readNBytes(4);
        if (header.length < 4) {
            throw new EOFException("帧头不完整");
        }
        int length = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16)
                | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (length < 0 || length > MAX_PAYLOAD) {
            throw new IOException("帧长度非法: " + length);
        }
        byte[] payload = in.readNBytes(length);
        if (payload.length < length) {
            throw new EOFException("帧载荷不完整");
        }
        return new Frame(type, payload);
    }
}
