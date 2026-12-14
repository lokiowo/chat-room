package com.chat.server.dao;

import com.chat.common.model.AnonymousIdentity;
import com.chat.server.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 匿名身份表访问。
 */
public class AnonDao {

    public AnonymousIdentity findActive(long groupId, long userId) throws SQLException {
        String sql = "SELECT id, group_id, user_id, anon_name, avatar_seed, reroll_used "
                + "FROM t_anonymous_identity WHERE group_id = ? AND user_id = ? AND revoked_at IS NULL";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, groupId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    public AnonymousIdentity findById(long id) throws SQLException {
        String sql = "SELECT id, group_id, user_id, anon_name, avatar_seed, reroll_used "
                + "FROM t_anonymous_identity WHERE id = ?";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    public List<String> activeNames(long groupId) throws SQLException {
        List<String> names = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT anon_name FROM t_anonymous_identity WHERE group_id = ? AND revoked_at IS NULL")) {
            ps.setLong(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    public long insert(long groupId, long userId, String anonName, int avatarSeed, boolean rerollUsed)
            throws SQLException {
        String sql = "INSERT INTO t_anonymous_identity(group_id, user_id, anon_name, avatar_seed, reroll_used) "
                + "VALUES(?, ?, ?, ?, ?)";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, groupId);
            ps.setLong(2, userId);
            ps.setString(3, anonName);
            ps.setInt(4, avatarSeed);
            ps.setBoolean(5, rerollUsed);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        throw new SQLException("插入匿名身份后未取到主键");
    }

    public void revoke(long id) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE t_anonymous_identity SET revoked_at = NOW() WHERE id = ? AND revoked_at IS NULL")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    public void markRerolled(long id) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE t_anonymous_identity SET reroll_used = 1 WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    public void revokeAll(long groupId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE t_anonymous_identity SET revoked_at = NOW() WHERE group_id = ? AND revoked_at IS NULL")) {
            ps.setLong(1, groupId);
            ps.executeUpdate();
        }
    }

    private AnonymousIdentity map(ResultSet rs) throws SQLException {
        AnonymousIdentity identity = new AnonymousIdentity();
        identity.id = rs.getLong("id");
        identity.groupId = rs.getLong("group_id");
        identity.userId = rs.getLong("user_id");
        identity.anonName = rs.getString("anon_name");
        identity.avatarSeed = rs.getInt("avatar_seed");
        identity.rerollUsed = rs.getBoolean("reroll_used");
        return identity;
    }
}
