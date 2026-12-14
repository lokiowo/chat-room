package com.chat.common.model;

/**
 * 消息实体。createdAt 用毫秒时间戳，便于直接序列化给客户端。
 */
public class Message {

    public long id;
    public String convKey;
    public int scope;
    public long senderId;
    public Long receiverId;
    public Long groupId;
    public String kind;
    public String content;
    public String mediaPath;
    public Integer durationMs;
    public Long anonIdentityId;
    public boolean recalled;
    public long createdAt;

    /** 展示用昵称：匿名消息填匿名名，否则填真实昵称。 */
    public String displayName;
    /** 匿名头像种子，非匿名为空。 */
    public Integer avatarSeed;
}
