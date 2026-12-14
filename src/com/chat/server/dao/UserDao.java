package com.chat.server.dao;

import com.chat.common.model.User;
import com.chat.server.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户表访问。所有 SQL 均为参数化。
 */
public class UserDao {

    public User findByUsername(String username) throws SQLException {
        String sql = "SELECT id, username, password_hash, salt, nickname, avatar_path, signature, status "
                + "FROM t_user WHERE username = ?";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    public User findById(long id) throws SQLException {
        String sql = "SELECT id, username, password_hash, salt, nickname, avatar_path, signature, status "
                + "FROM t_user WHERE id = ?";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    public List<User> search(String keyword, long excludeId, int limit) throws SQLException {
        String sql = "SELECT id, username, nickname, avatar_path, signature, status FROM t_user "
                + "WHERE id <> ? AND (username = ? OR nickname LIKE ?) ORDER BY username LIMIT ?";
        List<User> list = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, excludeId);
            ps.setString(2, keyword);
            ps.setString(3, "%" + keyword + "%");
            ps.setInt(4, limit);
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

    public long insert(String username, String passwordHash, String salt, String nickname) throws SQLException {
        String sql = "INSERT INTO t_user(username, password_hash, salt, nickname) VALUES(?, ?, ?, ?)";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, username);
            ps.setString(2, passwordHash);
            ps.setString(3, salt);
            ps.setString(4, nickname);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        throw new SQLException("插入用户后未取到主键");
    }

    public void updateLastLogin(long userId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE t_user SET last_login_at = NOW(), status = 1 WHERE id = ?")) {
            ps.setLong(1, userId);
            ps.executeUpdate();
        }
    }

    public void updateProfile(long userId, String nickname, String signature, String avatarPath)
            throws SQLException {        String sql = "UPDATE t_user SET nickname = ?, signature = ?, avatar_path = ? WHERE id = ?";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, nickname);
            ps.setString(2, signature);
            ps.setString(3, avatarPath);
            ps.setLong(4, userId);
            ps.executeUpdate();
        }
    }

    /** 头像路径对所有登录用户可见，用于 /api/media 的下载授权。 */
    public boolean isAvatarPath(String path) throws SQLException {
        if (path == null || !path.contains("/avatar-")) {
            return false;
        }
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM t_user WHERE avatar_path = ? LIMIT 1")) {
            ps.setString(1, path);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public void updateStatus(long userId, int status) throws SQLException {        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE t_user SET status = ? WHERE id = ?")) {
            ps.setInt(1, status);
            ps.setLong(2, userId);
            ps.executeUpdate();
        }
    }

    public void recordLogin(long userId, String ip, String client, boolean success) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO t_login_log(user_id, ip, client, success) VALUES(?, ?, ?, ?)")) {
            ps.setLong(1, userId);
            ps.setString(2, ip);
            ps.setString(3, client);
            ps.setBoolean(4, success);
            ps.executeUpdate();
        }
    }

    private User map(ResultSet rs) throws SQLException {
        User user = new User();
        user.id = rs.getLong("id");
        user.username = rs.getString("username");
        user.passwordHash = rs.getString("password_hash");
        user.salt = rs.getString("salt");
        user.nickname = rs.getString("nickname");
        user.avatarPath = rs.getString("avatar_path");
        user.signature = rs.getString("signature");
        user.status = rs.getInt("status");
        return user;
    }
}
