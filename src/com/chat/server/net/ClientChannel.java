package com.chat.server.net;

import com.chat.common.protocol.Envelope;

/**
 * 服务端向单个客户端推送消息的通道。TCP 与 SSE 各自实现。
 */
public interface ClientChannel {

    void push(Envelope envelope);

    /** 被同账号新连接替换时关闭旧通道。 */
    void close();
}
