package com.chat.server.service;

import com.chat.common.model.AnonymousIdentity;
import com.chat.common.model.Group;
import com.chat.common.model.Message;
import com.chat.common.model.User;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.chat.common.util.Json;
import com.chat.server.dao.AnonDao;
import com.chat.server.dao.FriendDao;
import com.chat.server.dao.GroupDao;
import com.chat.server.dao.MessageDao;
import com.chat.server.dao.UserDao;
import com.chat.server.media.MediaStore;
import com.chat.server.net.ChannelRegistry;
import com.chat.server.net.ClientChannel;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单聊：发送、历史分页、已读游标、离线补发。
 */
public final class MessageService {

    private static final int PAGE_SIZE = 20;
    private static final int MAX_CONTENT_LENGTH = 2000;
    private static final int MAX_STICKER_LENGTH = 16;
    private static final int MAX_VOICE_MS = 60_000;

    private final MessageDao messageDao = new MessageDao();
    private final FriendDao friendDao = new FriendDao();
    private final GroupDao groupDao = new GroupDao();
    private final AnonDao anonDao = new AnonDao();
    private final UserDao userDao = new UserDao();
    private final AnonService anonService = new AnonService();
    private final ChannelRegistry registry;
    private final MediaStore mediaStore;
    private final Map<Long, Object> deliveryLocks = new ConcurrentHashMap<>();

    public MessageService(ChannelRegistry registry, MediaStore mediaStore) {
        this.registry = registry;
        this.mediaStore = mediaStore;
    }

    public Envelope send(long senderId, JsonObject data) {
        return send(senderId, data, null);
    }

    /** trustedMedia 是转发场景下已确认可读的原消息媒体路径，可免去上传者校验。 */
    private Envelope send(long senderId, JsonObject data, String trustedMedia) {
        String scope = text(data, "scope");
        if ("group".equals(scope)) {
            return sendGroup(senderId, data, trustedMedia);
        }
        Long toId = longValue(data, "toUserId");
        String content = text(data, "content");
        String kind = kindOf(text(data, "kind"));
        String mediaPath = text(data, "mediaPath");
        Integer durationMs = intValue(data, "durationMs");
        if (toId == null || toId == senderId) {
            return fail(ErrorCode.ILLEGAL_TARGET, "非法的接收方");
        }
        synchronized (PairLocks.of(senderId, toId)) {
            try {
                if (friendDao.status(senderId, toId) != 1) {
                    return fail(ErrorCode.NO_PERMISSION, "对方不是你的好友");
                }
                Envelope invalid = validate(senderId, kind, content, mediaPath, durationMs, trustedMedia);
                if (invalid != null) {
                    return invalid;
                }
                if (content == null) {
                    content = "";
                }
                Message message = new Message();
                message.convKey = convKey(senderId, toId);
                message.scope = 1;
                message.senderId = senderId;
                message.receiverId = toId;
                message.kind = kind;
                message.content = content;
                message.mediaPath = mediaPath;
                message.durationMs = durationMs;

                long id = messageDao.insertWithOffline(message, List.of(toId));
                Message saved = messageDao.findById(id);
                decorate(saved);

                JsonObject payload = new JsonObject();
                payload.add("message", view(saved, senderId));
                JsonObject eventPayload = new JsonObject();
                eventPayload.add("message", view(saved));
                if (registry.push(toId, event("CHAT_NEW", eventPayload))) {
                    messageDao.markDelivered(toId, List.of(id));
                }
                return ok("已发送", payload);
            } catch (SQLException e) {
                return dbError("发送消息", e);
            }
        }
    }

    /** 转发：服务端校验原消息可读与目标权限，复制内容重新发送。 */
    public Envelope forward(long senderId, JsonObject data) {
        Long messageId = longValue(data, "messageId");
        if (messageId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少消息");
        }
        try {
            Message source = messageDao.findById(messageId);
            if (source == null || source.recalled) {
                return fail(ErrorCode.NOT_FOUND, "消息不存在或已撤回");
            }
            if (source.groupId != null) {
                if (!groupDao.isMember(source.groupId, senderId)) {
                    return fail(ErrorCode.NO_PERMISSION, "你不在该群");
                }
            } else if (source.senderId != senderId && source.receiverId != senderId) {
                return fail(ErrorCode.NO_PERMISSION, "无权转发该消息");
            }
            JsonObject copy = new JsonObject();
            copy.addProperty("kind", source.kind);
            if (source.content != null) {
                copy.addProperty("content", source.content);
            }
            if (source.mediaPath != null) {
                copy.addProperty("mediaPath", source.mediaPath);
            }
            if (source.durationMs != null) {
                copy.addProperty("durationMs", source.durationMs);
            }
            Long groupId = longValue(data, "groupId");
            if (groupId != null) {
                copy.addProperty("scope", "group");
                copy.addProperty("groupId", groupId);
                return sendGroup(senderId, copy, source.mediaPath);
            }
            Long toId = longValue(data, "toUserId");
            if (toId == null) {
                return fail(ErrorCode.INVALID_INPUT, "缺少转发目标");
            }
            copy.addProperty("toUserId", toId);
            return send(senderId, copy, source.mediaPath);
        } catch (SQLException e) {
            return dbError("转发消息", e);
        }
    }

    /** 匿名消息对外使用不含用户 ID 的别名，下载时再解析回真实路径。 */
    private static String anonMediaPath(Message message) {
        String ext = "";
        int dot = message.mediaPath.lastIndexOf('.');
        if (dot >= 0) {
            ext = message.mediaPath.substring(dot);
        }
        return "anon/" + message.id + ext;
    }

    /** 只允许群成员通过别名读取匿名媒体；撤回或非匿名消息一律拒绝。 */
    public String resolveAnonMedia(long userId, String alias) {
        if (alias == null || !alias.startsWith("anon/")) {
            return null;
        }
        String name = alias.substring("anon/".length());
        int dot = name.indexOf('.');
        String idPart = dot >= 0 ? name.substring(0, dot) : name;
        long messageId;
        try {
            messageId = Long.parseLong(idPart);
        } catch (NumberFormatException e) {
            return null;
        }
        try {
            Message message = messageDao.findById(messageId);
            if (message == null || message.recalled || message.anonIdentityId == null
                    || message.groupId == null || message.mediaPath == null) {
                return null;
            }
            if (!groupDao.isMember(message.groupId, userId)) {
                return null;
            }
            return message.mediaPath;
        } catch (SQLException e) {
            return null;
        }
    }

    public Envelope history(long userId, JsonObject data) {
        Long groupId = longValue(data, "groupId");
        if (groupId != null) {
            return groupHistory(userId, groupId, longValue(data, "beforeId"));
        }
        Long peerId = longValue(data, "peerId");
        Long beforeId = longValue(data, "beforeId");
        if (peerId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少会话对象");
        }
        try {
            if (friendDao.status(userId, peerId) != 1) {
                return fail(ErrorCode.NO_PERMISSION, "对方不是你的好友");
            }
            List<Message> messages = messageDao.history(
                    convKey(userId, peerId), beforeId == null ? 0L : beforeId, PAGE_SIZE);
            JsonArray array = new JsonArray();
            for (Message message : messages) {
                decorate(message);
                array.add(view(message, userId));
            }
            JsonObject payload = new JsonObject();
            payload.add("messages", array);
            payload.addProperty("hasMore", messages.size() == PAGE_SIZE);
            payload.addProperty("convKey", convKey(userId, peerId));
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("拉取历史消息", e);
        }
    }

    public Envelope read(long userId, JsonObject data) {
        String convKey = text(data, "convKey");
        Long lastMessageId = longValue(data, "lastMessageId");
        if (convKey == null || lastMessageId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少已读参数");
        }
        if (convKey.startsWith("g:")) {
            long groupId;
            try {
                groupId = Long.parseLong(convKey.substring(2));
            } catch (NumberFormatException e) {
                return fail(ErrorCode.INVALID_INPUT, "会话标识不合法");
            }
            try {
                if (!groupDao.isMember(groupId, userId)) {
                    return fail(ErrorCode.NO_PERMISSION, "你不在该群");
                }
                long maxId = messageDao.maxMessageId(convKey);
                messageDao.upsertRead(userId, convKey, Math.min(lastMessageId, maxId));
                return ok("ok", null);
            } catch (SQLException e) {
                return dbError("更新群已读", e);
            }
        }
        String[] parts = convKey.split(":");
        if (parts.length != 2) {
            return fail(ErrorCode.INVALID_INPUT, "会话标识不合法");
        }
        long left;
        long right;
        try {
            left = Long.parseLong(parts[0]);
            right = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return fail(ErrorCode.INVALID_INPUT, "会话标识不合法");
        }
        if (userId != left && userId != right) {
            return fail(ErrorCode.NO_PERMISSION, "无权操作该会话");
        }
        try {
            // 游标不能超过会话实际最大消息 ID，防止伪造把未读永久跳过
            long maxId = messageDao.maxMessageId(convKey);
            long cursor = Math.min(lastMessageId, maxId);
            messageDao.upsertRead(userId, convKey, cursor);
            return ok("ok", null);
        } catch (SQLException e) {
            return dbError("更新已读", e);
        }
    }

    /** 会话列表：好友与群各一条，带最后一条消息与未读数。 */
    public Envelope conversations(long userId) {
        try {
            JsonArray array = new JsonArray();
            for (User friend : friendDao.friends(userId)) {
                String key = convKey(userId, friend.id);
                JsonObject item = new JsonObject();
                item.addProperty("kind", "friend");
                item.addProperty("id", friend.id);
                item.addProperty("name", friend.nickname);
                if (friend.avatarPath != null) {
                    item.addProperty("avatarPath", friend.avatarPath);
                }
                item.addProperty("convKey", key);
                item.addProperty("online", registry.isOnline(friend.id));
                item.addProperty("unread", messageDao.unreadCount(
                        key, userId, messageDao.lastReadId(userId, key)));
                Message last = messageDao.lastMessage(key);
                if (last != null) {
                    item.add("lastMessage", brief(last));
                }
                array.add(item);
            }
            for (Group group : groupDao.listForUser(userId)) {
                String key = "g:" + group.id;
                JsonObject item = new JsonObject();
                item.addProperty("kind", "group");
                item.addProperty("id", group.id);
                item.addProperty("name", group.name);
                item.addProperty("convKey", key);
                item.addProperty("ownerId", group.ownerId);
                item.addProperty("anonymousEnabled", group.anonymousEnabled);
                item.addProperty("unread", messageDao.unreadCount(
                        key, userId, messageDao.lastReadId(userId, key)));
                Message last = messageDao.lastMessage(key);
                if (last != null) {
                    item.add("lastMessage", brief(last));
                }
                array.add(item);
            }
            JsonObject payload = new JsonObject();
            payload.add("conversations", array);
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("拉取会话列表", e);
        }
    }

    private JsonObject brief(Message message) {
        JsonObject json = new JsonObject();
        json.addProperty("id", message.id);
        json.addProperty("kind", message.kind);
        json.addProperty("content", message.recalled ? "已撤回一条消息" : message.content);
        json.addProperty("recalled", message.recalled);
        json.addProperty("createdAt", message.createdAt);
        return json;
    }

    /** 撤回两分钟内的本人消息；匿名群消息不携带真实用户 ID。 */
    public Envelope recall(long userId, JsonObject data) {
        Long messageId = longValue(data, "messageId");
        if (messageId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少消息");
        }
        try {
            Message message = messageDao.findById(messageId);
            if (message == null || message.recalled) {
                return fail(ErrorCode.NOT_FOUND, "消息不存在或已撤回");
            }
            if (message.senderId != userId) {
                return fail(ErrorCode.NO_PERMISSION, "只能撤回自己的消息");
            }
            if (!messageDao.recall(messageId, userId)) {
                return fail(ErrorCode.RECALL_TIMEOUT, "超过 2 分钟，无法撤回");
            }
            JsonObject payload = new JsonObject();
            payload.addProperty("messageId", messageId);
            payload.addProperty("convKey", message.convKey);
            if (message.groupId != null) {
                payload.addProperty("groupId", message.groupId);
                if (message.anonIdentityId == null) {
                    payload.addProperty("userId", userId);
                }
                Envelope event = event("MESSAGE_RECALL", payload);
                for (Long memberId : groupDao.memberIds(message.groupId)) {
                    registry.push(memberId, event);
                }
            } else {
                payload.addProperty("receiverId", message.receiverId);
                Envelope event = event("MESSAGE_RECALL", payload);
                registry.push(userId, event);
                registry.push(message.receiverId, event);
            }
            return ok("已撤回", null);
        } catch (SQLException e) {
            return dbError("撤回消息", e);
        }
    }

    /** 登录成功后补发离线消息。同一用户的补发串行化，避免并发登录重复推送。 */
    public void deliverOffline(long userId, ClientChannel channel) {
        Object lock = deliveryLocks.computeIfAbsent(userId, key -> new Object());
        synchronized (lock) {
            try {
                List<Message> pending = messageDao.pendingOffline(userId);
                if (pending.isEmpty()) {
                    return;
                }
                for (Message message : pending) {
                    decorate(message);
                    JsonObject payload = new JsonObject();
                    payload.add("message", view(message));
                    channel.push(event("CHAT_NEW", payload));
                    // 逐条确认，中途失败不会重发已经送达的消息
                    messageDao.markDelivered(userId, List.of(message.id));
                }
            } catch (Exception e) {
                System.err.println("[MESSAGE] 补发离线消息失败: " + e.getMessage());
            }
        }
    }

    private Envelope sendGroup(long senderId, JsonObject data, String trustedMedia) {
        Long groupId = longValue(data, "groupId");
        String content = text(data, "content");
        String kind = kindOf(text(data, "kind"));
        String mediaPath = text(data, "mediaPath");
        Integer durationMs = intValue(data, "durationMs");
        if (groupId == null) {
            return fail(ErrorCode.INVALID_INPUT, "缺少群");
        }
        synchronized (GroupLocks.of(groupId)) {
            try {
                if (!groupDao.isMember(groupId, senderId)) {
                    return fail(ErrorCode.NO_PERMISSION, "你不在该群");
                }
                Envelope invalid = validate(senderId, kind, content, mediaPath, durationMs, trustedMedia);
                if (invalid != null) {
                    return invalid;
                }
                if (content == null) {
                    content = "";
                }
                Group group = groupDao.findById(groupId);
                if (group == null) {
                    return fail(ErrorCode.NOT_FOUND, "群不存在");
                }
                AnonymousIdentity identity = group.anonymousEnabled
                        ? anonService.ensure(groupId, senderId) : null;

                Message message = new Message();
                message.convKey = "g:" + groupId;
                message.scope = 2;
                message.senderId = senderId;
                message.groupId = groupId;
                message.kind = kind;
                message.content = content;
                message.mediaPath = mediaPath;
                message.durationMs = durationMs;
                message.anonIdentityId = identity == null ? null : identity.id;

                List<Long> recipients = new ArrayList<>();
                for (Long memberId : groupDao.memberIds(groupId)) {
                    if (memberId != senderId) {
                        recipients.add(memberId);
                    }
                }

                long id = messageDao.insertWithOffline(message, recipients);
                Message saved = messageDao.findById(id);
                decorate(saved);
                JsonObject senderView = view(saved, senderId);
                JsonObject receiverView = view(saved);

                JsonObject payload = new JsonObject();
                payload.add("message", senderView);
                JsonObject eventPayload = new JsonObject();
                eventPayload.add("message", receiverView);
                Envelope event = event("CHAT_NEW", eventPayload);
                for (Long memberId : recipients) {
                    if (registry.push(memberId, event)) {
                        messageDao.markDelivered(memberId, List.of(id));
                    }
                }
                return ok("已发送", payload);
            } catch (SQLException e) {
                return dbError("发送群消息", e);
            }
        }
    }

    private Envelope groupHistory(long userId, long groupId, Long beforeId) {
        try {
            if (!groupDao.isMember(groupId, userId)) {
                return fail(ErrorCode.NO_PERMISSION, "你不在该群");
            }
            String convKey = "g:" + groupId;
            List<Message> messages = messageDao.history(
                    convKey, beforeId == null ? 0L : beforeId, PAGE_SIZE);
            JsonArray array = new JsonArray();
            for (Message message : messages) {
                decorate(message);
                array.add(view(message, userId));
            }
            JsonObject payload = new JsonObject();
            payload.add("messages", array);
            payload.addProperty("hasMore", messages.size() == PAGE_SIZE);
            payload.addProperty("convKey", convKey);
            return ok("ok", payload);
        } catch (SQLException e) {
            return dbError("拉取群历史", e);
        }
    }

    /** 填充展示名与匿名头像种子；匿名身份丢失时不回退真实昵称。 */
    private void decorate(Message message) throws SQLException {
        if (message.anonIdentityId != null) {
            AnonymousIdentity identity = anonDao.findById(message.anonIdentityId);
            message.displayName = identity == null ? "匿名用户" : identity.anonName;
            message.avatarSeed = identity == null ? 0 : identity.avatarSeed;
            return;
        }
        User user = userDao.findById(message.senderId);
        message.displayName = user == null ? "未知用户" : user.nickname;
    }

    /** 匿名消息剔除真实发送者与身份主键，避免接收方反查真人。 */
    private JsonObject view(Message message) {
        return view(message, -1L);
    }

    /** viewerId 为发送者时额外标记 mine，让匿名消息也能看到撤回入口。 */
    private JsonObject view(Message message, long viewerId) {
        JsonObject json = Json.toTree(message).getAsJsonObject();
        if (message.anonIdentityId != null) {
            json.remove("senderId");
            json.remove("anonIdentityId");
            if (message.mediaPath != null) {
                json.addProperty("mediaPath", anonMediaPath(message));
            }
            if (viewerId == message.senderId) {
                json.addProperty("mine", true);
            }
        } else {
            String avatarPath = avatarPathOf(message.senderId);
            if (avatarPath != null) {
                json.addProperty("avatarPath", avatarPath);
            }
        }
        return json;
    }

    /** 头像路径随消息返回，客户端直接渲染；查不到时返回 null。 */
    private String avatarPathOf(long userId) {
        try {
            User user = userDao.findById(userId);
            return user == null ? null : user.avatarPath;
        } catch (SQLException e) {
            return null;
        }
    }

    public static String convKey(long a, long b) {
        long min = Math.min(a, b);
        long max = Math.max(a, b);
        return min + ":" + max;
    }

    private Envelope event(String name, JsonObject payload) {
        payload.addProperty("event", name);
        Envelope env = new Envelope();
        env.type = MsgType.EVENT;
        env.ts = System.currentTimeMillis();
        env.data = payload;
        return env;
    }

    /** 下载前校验：上传者本人、头像，或能通过某条消息看到该媒体。 */
    public boolean canAccessMedia(long userId, String path) {
        try {
            Long owner = mediaStore.ownerOf(path);
            if (owner != null && owner == userId) {
                return true;
            }
            if (userDao.isAvatarPath(path)) {
                return true;
            }
            return messageDao.canAccessMedia(userId, path);
        } catch (SQLException e) {
            return false;
        }
    }

    /** 返回 null 表示通过；媒体消息的 content 可以为空，但必须是本人上传或转发的真实文件。 */
    private Envelope validate(long senderId, String kind, String content,
                              String mediaPath, Integer durationMs, String trustedMedia) {
        switch (kind) {
            case "text" -> {
                if (mediaPath != null) {
                    return fail(ErrorCode.INVALID_INPUT, "文本消息不能携带媒体");
                }
                if (content == null || content.isBlank()) {
                    return fail(ErrorCode.INVALID_INPUT, "消息不能为空");
                }
                if (content.length() > MAX_CONTENT_LENGTH) {
                    return fail(ErrorCode.INVALID_INPUT, "消息不能超过 " + MAX_CONTENT_LENGTH + " 字");
                }
            }
            case "sticker" -> {
                if (mediaPath != null) {
                    return fail(ErrorCode.INVALID_INPUT, "表情消息不能携带媒体");
                }
                if (content == null || content.isBlank()) {
                    return fail(ErrorCode.INVALID_INPUT, "表情不能为空");
                }
                if (content.length() > MAX_STICKER_LENGTH) {
                    return fail(ErrorCode.INVALID_INPUT, "表情标识过长");
                }
            }
            case "image", "doodle" -> {
                if (!mediaAllowed(senderId, mediaPath, kind, trustedMedia)) {
                    return fail(ErrorCode.MEDIA_LIMIT, "图片不存在、类型不符或不属于你");
                }
                if (content != null && content.length() > MAX_CONTENT_LENGTH) {
                    return fail(ErrorCode.INVALID_INPUT, "消息不能超过 " + MAX_CONTENT_LENGTH + " 字");
                }
            }
            case "voice" -> {
                if (!mediaAllowed(senderId, mediaPath, kind, trustedMedia)) {
                    return fail(ErrorCode.MEDIA_LIMIT, "语音不存在、类型不符或不属于你");
                }
                if (durationMs == null || durationMs < 100 || durationMs > MAX_VOICE_MS) {
                    return fail(ErrorCode.INVALID_INPUT, "语音时长需在 1-60 秒");
                }
            }
            default -> {
                return fail(ErrorCode.INVALID_INPUT, "不支持的消息类型");
            }
        }
        return null;
    }

    /** 转发时 trustedMedia 由服务端从原消息带出，客户端无法伪造。 */
    private boolean mediaAllowed(long senderId, String mediaPath, String kind, String trustedMedia) {
        if (mediaPath == null || mediaPath.isBlank()) {
            return false;
        }
        if (mediaPath.equals(trustedMedia) && mediaStore.matches(mediaPath, kind)) {
            return true;
        }
        return ownedMedia(senderId, mediaPath, kind);
    }

    private boolean ownedMedia(long senderId, String mediaPath, String kind) {
        Long owner = mediaStore.ownerOf(mediaPath);
        return owner != null && owner == senderId && mediaStore.matches(mediaPath, kind);
    }

    private static String kindOf(String kind) {
        return kind == null || kind.isBlank() ? "text" : kind.trim().toLowerCase(Locale.ROOT);
    }

    private Integer intValue(JsonObject data, String key) {
        Long value = longValue(data, key);
        if (value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            return null;
        }
        return value.intValue();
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

    private Long longValue(JsonObject data, String key) {
        if (data == null || !data.has(key)) {
            return null;
        }
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        try {
            return element.getAsLong();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Envelope ok(String message, JsonObject payload) {
        Envelope env = new Envelope();
        env.type = MsgType.ACK;
        env.ts = System.currentTimeMillis();
        env.code = ErrorCode.OK;
        env.msg = message;
        env.data = payload;
        return env;
    }

    private Envelope fail(int code, String message) {
        Envelope env = new Envelope();
        env.type = MsgType.ACK;
        env.ts = System.currentTimeMillis();
        env.code = code;
        env.msg = message;
        return env;
    }

    private Envelope dbError(String action, SQLException e) {
        System.err.println("[MESSAGE] " + action + "失败: " + e.getMessage());
        return fail(ErrorCode.INTERNAL, "数据库错误");
    }
}
