package com.chat.common.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;

/**
 * Gson 单例，避免各处重复创建。
 */
public final class Json {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private Json() {
    }

    public static String toJson(Object value) {
        return GSON.toJson(value);
    }

    public static <T> T fromJson(String text, Class<T> type) {
        return GSON.fromJson(text, type);
    }

    public static JsonElement toTree(Object value) {
        return GSON.toJsonTree(value);
    }
}
