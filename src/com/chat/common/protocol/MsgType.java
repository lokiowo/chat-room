package com.chat.common.protocol;

/**
 * 消息类型常量。M0 阶段只需要心跳与错误。
 */
public final class MsgType {

    public static final String PING = "PING";
    public static final String PONG = "PONG";
    public static final String ERROR = "ERROR";
    public static final String ACK = "ACK";
    public static final String REGISTER = "REGISTER";
    public static final String LOGIN = "LOGIN";
    public static final String LOGOUT = "LOGOUT";
    public static final String EVENT = "EVENT";
    public static final String FRIEND_SEARCH = "FRIEND_SEARCH";
    public static final String FRIEND_REQUEST = "FRIEND_REQUEST";
    public static final String FRIEND_HANDLE = "FRIEND_HANDLE";
    public static final String FRIEND_LIST = "FRIEND_LIST";
    public static final String FRIEND_DELETE = "FRIEND_DELETE";
    public static final String PROFILE_UPDATE = "PROFILE_UPDATE";
    public static final String CHAT_SEND = "CHAT_SEND";
    public static final String CHAT_HISTORY = "CHAT_HISTORY";
    public static final String CHAT_READ = "CHAT_READ";
    public static final String CHAT_RECALL = "CHAT_RECALL";
    public static final String CHAT_FORWARD = "CHAT_FORWARD";
    public static final String CONV_LIST = "CONV_LIST";
    public static final String GROUP_CREATE = "GROUP_CREATE";
    public static final String GROUP_LIST = "GROUP_LIST";
    public static final String GROUP_INFO = "GROUP_INFO";
    public static final String GROUP_INVITE = "GROUP_INVITE";
    public static final String GROUP_QUIT = "GROUP_QUIT";
    public static final String GROUP_DISMISS = "GROUP_DISMISS";
    public static final String ANON_TOGGLE = "ANON_TOGGLE";
    public static final String ANON_REROLL = "ANON_REROLL";
    public static final String MEDIA_BEGIN = "MEDIA_BEGIN";
    public static final String MEDIA_END = "MEDIA_END";
    public static final String GAME_INVITE = "GAME_INVITE";
    public static final String GAME_ACCEPT = "GAME_ACCEPT";
    public static final String GAME_DECLINE = "GAME_DECLINE";
    public static final String GAME_MOVE = "GAME_MOVE";
    public static final String GAME_RESIGN = "GAME_RESIGN";
    public static final String GAME_STATE = "GAME_STATE";
    public static final String GAME_PENDING = "GAME_PENDING";
    public static final String CALL_INVITE = "CALL_INVITE";
    public static final String CALL_ACCEPT = "CALL_ACCEPT";
    public static final String CALL_HANGUP = "CALL_HANGUP";

    private MsgType() {
    }
}
