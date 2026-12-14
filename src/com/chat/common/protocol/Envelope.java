package com.chat.common.protocol;

import com.google.gson.JsonObject;

/**
 * 所有 JSON 帧共用的信封。
 */
public class Envelope {

    public String id;
    public String type;
    public long ts;
    public String token;
    public int code;
    public String msg;
    public JsonObject data;
}
