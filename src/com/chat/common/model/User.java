package com.chat.common.model;

/**
 * 用户实体。passwordHash 与 salt 只在服务端使用，不随响应下发。
 */
public class User {

    public long id;
    public String username;
    public String passwordHash;
    public String salt;
    public String nickname;
    public String avatarPath;
    public String signature;
    public int status;
}
