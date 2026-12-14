package com.chat.server.dao;

import com.chat.common.model.User;
import com.chat.server.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * 好友关系表访问。关系双向各存一行。
 */
public class FriendDao {

    public boolean exists(long userId, long friendId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM t_friend WHERE user_id = ? AND friend_id = ?")) {
            ps.setLong(1, userId);
            ps.setLong(2, friendId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** 返回 -1 表示没有关系，0 申请中，1 已通过，2 已拉黑。 */
    public int status(long userId, long friendId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT status FROM t_friend WHERE user_id = ? AND friend_id = ?")) {
            ps.setLong(1, userId);
            ps.setLong(2, friendId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    public void insert(long userId, long friendId, int status) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO t_friend(user_id, friend_id, status) VALUES(?, ?, ?) "
                             + "ON DUPLICATE KEY UPDATE status = ?")) {
            ps.setLong(1, userId);
            ps.setLong(2, friendId);
            ps.setInt(3, status);
            ps.setInt(4, status);
            ps.executeUpdate();
        }
    }

    /** 同意申请：把申请行置为通过，并补上反向关系。 */
    public void accept(long requesterId, long accepterId) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            boolean oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE t_friend SET status = 1 WHERE user_id = ? AND friend_id = ?")) {
                    ps.setLong(1, requesterId);
                    ps.setLong(2, accepterId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO t_friend(user_id, friend_id, status) VALUES(?, ?, 1) "
                                + "ON DUPLICATE KEY UPDATE status = 1")) {
                    ps.setLong(1, accepterId);
                    ps.setLong(2, requesterId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(oldAutoCommit);
            }
        }
    }

    public void deletePair(long userA, long userB) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM t_friend WHERE (user_id = ? AND friend_id = ?) "
                             + "OR (user_id = ? AND friend_id = ?)")) {
            ps.setLong(1, userA);
            ps.setLong(2, userB);
            ps.setLong(3, userB);
            ps.setLong(4, userA);
            ps.executeUpdate();
        }
    }

    public List<User> friends(long userId) throws SQLException {
        return relatedUsers(userId, false);
    }

    public List<User> incoming(long userId) throws SQLException {
        return relatedUsers(userId, true);
    }

    private List<User> relatedUsers(long userId, boolean incoming) throws SQLException {
        String sql = "SELECT u.id, u.username, u.nickname, u.avatar_path, u.signature, u.status "
                + "FROM t_friend f JOIN t_user u ON u.id = "
                + (incoming ? "f.user_id WHERE f.friend_id = ? AND f.status = 0"
                            : "f.friend_id WHERE f.user_id = ? AND f.status = 1")
                + " ORDER BY u.nickname";
        List<User> list = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    User user = new User();
                    user.id = rs.getLong("id");
                    user.username = rs.getString("username");
                    user.nickname = rs.getString("nickname");
                    user.avatarPath = rs.getString("avatar_path");
                    user.signature = rs.getString("signature");
                    user.status = rs.getInt("status");
                    list.add(user);
                }
            }
        }
        return list;
    }

    public List<Long> friendIds(long userId) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT friend_id FROM t_friend WHERE user_id = ? AND status = 1")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }
}
