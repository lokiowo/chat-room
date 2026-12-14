package com.chat.server.service;

import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.server.dao.UserDao;
import com.chat.server.media.MediaStore;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.sql.SQLException;

/**
 * 个人资料：昵称、签名、头像。头像必须是本人上传的图片。
 */
public final class ProfileService {

    private final UserDao userDao = new UserDao();
    private final MediaStore mediaStore;

    public ProfileService(MediaStore mediaStore) {
        this.mediaStore = mediaStore;
    }

    public Envelope update(long userId, JsonObject data) {
        try {
            User user = userDao.findById(userId);
            if (user == null) {
                return fail(ErrorCode.UNAUTHORIZED, "用户不存在");
            }
            String nickname = user.nickname;
            if (data != null && data.has("nickname")) {
                JsonElement element = data.get("nickname");
                if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                        || !element.getAsJsonPrimitive().isString()) {
                    return fail(ErrorCode.INVALID_INPUT, "昵称格式不正确");
                }
                String value = element.getAsString();
                if (value.isBlank() || value.trim().length() > 32) {
                    return fail(ErrorCode.INVALID_INPUT, "昵称需为 1-32 个字符");
                }
                nickname = value.trim();
            }
            String signature = user.signature;
            if (data != null && data.has("signature")) {
                JsonElement element = data.get("signature");
                if (element == null || element.isJsonNull()) {
                    signature = null;
                } else if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    return fail(ErrorCode.INVALID_INPUT, "签名格式不正确");
                } else {
                    String value = element.getAsString();
                    if (value.length() > 128) {
                        return fail(ErrorCode.INVALID_INPUT, "签名不能超过 128 字");
                    }
                    signature = value.isBlank() ? null : value.trim();
                }
            }
            String avatar = user.avatarPath;
            if (data != null && data.has("avatarPath")) {
                JsonElement element = data.get("avatarPath");
                if (element == null || element.isJsonNull()) {
                    avatar = null;
                } else if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    return fail(ErrorCode.INVALID_INPUT, "头像格式不正确");
                } else {
                    String value = element.getAsString();
                    if (value.isBlank()) {
                        avatar = null;
                    } else {
                        Long owner = mediaStore.ownerOf(value);
                        if (owner == null || owner != userId || !mediaStore.matches(value, "image")) {
                            return fail(ErrorCode.MEDIA_LIMIT, "头像必须是本人上传的图片");
                        }
                        if (value.contains("/avatar-")) {
                            avatar = value;
                        } else {
                            try {
                                avatar = mediaStore.makeAvatar(userId, value);
                            } catch (MediaStore.MediaException e) {
                                return fail(ErrorCode.MEDIA_LIMIT, e.getMessage());
                            }
                        }
                    }
                }
            }
            userDao.updateProfile(userId, nickname, signature, avatar);

            JsonObject payload = new JsonObject();
            payload.add("user", userJson(user, nickname, signature, avatar));
            return ok("资料已更新", payload);
        } catch (SQLException e) {
            System.err.println("[PROFILE] 更新资料失败: " + e.getMessage());
            return fail(ErrorCode.INTERNAL, "数据库错误");
        }
    }

    private JsonObject userJson(User user, String nickname, String signature, String avatar) {
        JsonObject json = new JsonObject();
        json.addProperty("id", user.id);
        json.addProperty("username", user.username);
        json.addProperty("nickname", nickname);
        json.addProperty("signature", signature);
        json.addProperty("avatarPath", avatar);
        return json;
    }

    private String text(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return null;
        }
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        return element.getAsString();
    }

    private Envelope ok(String message, JsonObject payload) {
        Envelope envelope = new Envelope();
        envelope.type = MsgType.ACK;
        envelope.ts = System.currentTimeMillis();
        envelope.code = ErrorCode.OK;
        envelope.msg = message;
        envelope.data = payload;
        return envelope;
    }

    private Envelope fail(int code, String message) {
        Envelope envelope = new Envelope();
        envelope.type = MsgType.ACK;
        envelope.ts = System.currentTimeMillis();
        envelope.code = code;
        envelope.msg = message;
        return envelope;
    }
}
