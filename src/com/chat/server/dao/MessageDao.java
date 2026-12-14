package com.chat.server.dao;

import com.chat.common.model.Message;
import com.chat.server.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 消息表与离线队列表访问。
 */
public class MessageDao {

    private static final String COLUMNS = "id, conv_key, scope, sender_id, receiver_id, group_id, kind, "
            + "content, media_path, duration_ms, anon_identity_id, recalled, created_at";

    public long insert(Message message) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            return insert(conn, message);
        }
    }

    /** 写消息与离线入队放在同一事务，保证投递记录不会只落一半。 */
    public long insertWithOffline(Message message, List<Long> recipients) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            boolean oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                long id = insert(conn, message);
                if (!recipients.isEmpty()) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT IGNORE INTO t_offline_message(user_id, message_id) VALUES(?, ?)")) {
                        for (Long userId : recipients) {
                            ps.setLong(1, userId);
                            ps.setLong(2, id);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                conn.commit();
                return id;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(oldAutoCommit);
            }
        }
    }

    private long insert(Connection conn, Message message) throws SQLException {
        String sql = "INSERT INTO t_message(conv_key, scope, sender_id, receiver_id, group_id, kind, "
                + "content, media_path, duration_ms, anon_identity_id, created_at) "
                + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(3))";
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, message.convKey);
            ps.setInt(2, message.scope);
            ps.setLong(3, message.senderId);
            setNullableLong(ps, 4, message.receiverId);
            setNullableLong(ps, 5, message.groupId);
            ps.setString(6, message.kind);
            ps.setString(7, message.content);
            ps.setString(8, message.mediaPath);
            if (message.durationMs == null) {
                ps.setNull(9, java.sql.Types.INTEGER);
            } else {
                ps.setInt(9, message.durationMs);
            }
            setNullableLong(ps, 10, message.anonIdentityId);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        throw new SQLException("插入消息后未取到主键");
    }

    public Message findById(long id) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT " + COLUMNS + " FROM t_message WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    /** 倒序取 limit 条后翻转，返回按 id 升序。 */
    public List<Message> history(String convKey, long beforeId, int limit) throws SQLException {
        String sql = "SELECT " + COLUMNS + " FROM t_message WHERE conv_key = ? AND id < ? "
                + "ORDER BY id DESC LIMIT ?";
        List<Message> list = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, convKey);
            ps.setLong(2, beforeId <= 0 ? Long.MAX_VALUE : beforeId);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(map(rs));
                }
            }
        }
        Collections.reverse(list);
        return list;
    }

    public void enqueueOffline(long userId, long messageId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT IGNORE INTO t_offline_message(user_id, message_id) VALUES(?, ?)")) {
            ps.setLong(1, userId);
            ps.setLong(2, messageId);
            ps.executeUpdate();
        }
    }

    public List<Message> pendingOffline(long userId) throws SQLException {
        String sql = "SELECT m." + COLUMNS.replace(", ", ", m.") + " FROM t_offline_message o "
                + "JOIN t_message m ON m.id = o.message_id "
                + "WHERE o.user_id = ? AND o.delivered = 0 ORDER BY m.id";
        List<Message> list = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(map(rs));
                }
            }
        }
        return list;
    }

    public void markDelivered(long userId, List<Long> messageIds) throws SQLException {
        if (messageIds.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder(
                "UPDATE t_offline_message SET delivered = 1 WHERE user_id = ? AND message_id IN (");
        for (int i = 0; i < messageIds.size(); i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        sql.append(")");
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            ps.setLong(1, userId);
            for (int i = 0; i < messageIds.size(); i++) {
                ps.setLong(i + 2, messageIds.get(i));
            }
            ps.executeUpdate();
        }
    }

    public Message lastMessage(String convKey) throws SQLException {
        List<Message> list = history(convKey, Long.MAX_VALUE, 1);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 未读数：比已读游标新、非本人发送、未撤回。 */
    public int unreadCount(String convKey, long userId, long afterId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM t_message WHERE conv_key = ? AND id > ? "
                + "AND sender_id <> ? AND recalled = 0";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, convKey);
            ps.setLong(2, afterId);
            ps.setLong(3, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public void upsertRead(long userId, String convKey, long lastMessageId) throws SQLException {
        String sql = "INSERT INTO t_message_read(user_id, conv_key, last_read_message_id) VALUES(?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE last_read_message_id = GREATEST(last_read_message_id, ?)";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, convKey);
            ps.setLong(3, lastMessageId);
            ps.setLong(4, lastMessageId);
            ps.executeUpdate();
        }
    }

    public long maxMessageId(String convKey) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COALESCE(MAX(id), 0) FROM t_message WHERE conv_key = ?")) {
            ps.setString(1, convKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    /** 只允许发送者撤回两分钟内的消息，返回是否真的更新。 */
    public boolean recall(long id, long senderId) throws SQLException {
        String sql = "UPDATE t_message SET recalled = 1 WHERE id = ? AND sender_id = ? "
                + "AND recalled = 0 AND created_at >= NOW(3) - INTERVAL 2 MINUTE";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.setLong(2, senderId);
            return ps.executeUpdate() > 0;
        }
    }

    /** 媒体授权与历史一致：未撤回；私聊要求好友关系仍在，群聊要求仍是成员。 */
    public boolean canAccessMedia(long userId, String mediaPath) throws SQLException {
        String sql = "SELECT 1 FROM t_message m "
                + "LEFT JOIN t_group_member gm ON gm.group_id = m.group_id AND gm.user_id = ? "
                + "LEFT JOIN t_friend f ON f.user_id = m.sender_id AND f.friend_id = m.receiver_id "
                + "AND f.status = 1 "
                + "WHERE m.media_path = ? AND m.recalled = 0 "
                + "AND m.kind IN ('image', 'doodle', 'voice') "
                + "AND ((m.group_id IS NULL AND (m.sender_id = ? OR m.receiver_id = ?) "
                + "AND f.status = 1) OR (m.group_id IS NOT NULL AND gm.user_id IS NOT NULL)) "
                + "LIMIT 1";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, mediaPath);
            ps.setLong(3, userId);
            ps.setLong(4, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public long lastReadId(long userId, String convKey) throws SQLException {        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT last_read_message_id FROM t_message_read WHERE user_id = ? AND conv_key = ?")) {
            ps.setLong(1, userId);
            ps.setString(2, convKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private Message map(ResultSet rs) throws SQLException {
        Message message = new Message();
        message.id = rs.getLong("id");
        message.convKey = rs.getString("conv_key");
        message.scope = rs.getInt("scope");
        message.senderId = rs.getLong("sender_id");
        message.receiverId = rs.getObject("receiver_id") == null ? null : rs.getLong("receiver_id");
        message.groupId = rs.getObject("group_id") == null ? null : rs.getLong("group_id");
        message.kind = rs.getString("kind");
        message.content = rs.getString("content");
        message.mediaPath = rs.getString("media_path");
        message.durationMs = rs.getObject("duration_ms") == null ? null : rs.getInt("duration_ms");
        message.anonIdentityId = rs.getObject("anon_identity_id") == null ? null : rs.getLong("anon_identity_id");
        message.recalled = rs.getBoolean("recalled");
        message.createdAt = rs.getTimestamp("created_at").getTime();
        return message;
    }
}
