package com.chat.server.dao;

import com.chat.common.model.Group;
import com.chat.server.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 群与群成员表访问。
 */
public class GroupDao {

    public long create(String name, long ownerId) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            boolean oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                long groupId;
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO t_group(name, owner_id) VALUES(?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, name);
                    ps.setLong(2, ownerId);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        groupId = keys.getLong(1);
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO t_group_member(group_id, user_id, role) VALUES(?, ?, 2)")) {
                    ps.setLong(1, groupId);
                    ps.setLong(2, ownerId);
                    ps.executeUpdate();
                }
                conn.commit();
                return groupId;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(oldAutoCommit);
            }
        }
    }

    public Group findById(long groupId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT id, name, owner_id, anonymous_enabled FROM t_group WHERE id = ?")) {
            ps.setLong(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    public boolean isMember(long groupId, long userId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM t_group_member WHERE group_id = ? AND user_id = ?")) {
            ps.setLong(1, groupId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public int roleOf(long groupId, long userId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT role FROM t_group_member WHERE group_id = ? AND user_id = ?")) {
            ps.setLong(1, groupId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    public void addMember(long groupId, long userId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT IGNORE INTO t_group_member(group_id, user_id) VALUES(?, ?)")) {
            ps.setLong(1, groupId);
            ps.setLong(2, userId);
            ps.executeUpdate();
        }
    }

    public void removeMember(long groupId, long userId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM t_group_member WHERE group_id = ? AND user_id = ?")) {
            ps.setLong(1, groupId);
            ps.setLong(2, userId);
            ps.executeUpdate();
        }
    }

    /**
     * 原子退群：锁定群行后决定转让、解散或普通退出。
     * 返回 -1 不在群，0 普通退出，1 转让后退群，2 群已解散。
     */
    public int leave(long groupId, long userId) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            boolean oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                long ownerId;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT owner_id FROM t_group WHERE id = ? FOR UPDATE")) {
                    ps.setLong(1, groupId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            conn.rollback();
                            return -1;
                        }
                        ownerId = rs.getLong(1);
                    }
                }

                int role;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT role FROM t_group_member WHERE group_id = ? AND user_id = ? FOR UPDATE")) {
                    ps.setLong(1, groupId);
                    ps.setLong(2, userId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            conn.rollback();
                            return -1;
                        }
                        role = rs.getInt(1);
                    }
                }

                if (role == 2) {
                    Long successor = null;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT user_id FROM t_group_member WHERE group_id = ? AND user_id <> ? "
                                    + "ORDER BY joined_at, id LIMIT 1 FOR UPDATE")) {
                        ps.setLong(1, groupId);
                        ps.setLong(2, userId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                successor = rs.getLong(1);
                            }
                        }
                    }
                    if (successor == null) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "DELETE FROM t_group_member WHERE group_id = ?")) {
                            ps.setLong(1, groupId);
                            ps.executeUpdate();
                        }
                        try (PreparedStatement ps = conn.prepareStatement(
                                "DELETE FROM t_group WHERE id = ?")) {
                            ps.setLong(1, groupId);
                            ps.executeUpdate();
                        }
                        conn.commit();
                        return 2;
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE t_group SET owner_id = ? WHERE id = ?")) {
                        ps.setLong(1, successor);
                        ps.setLong(2, groupId);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE t_group_member SET role = 2 WHERE group_id = ? AND user_id = ?")) {
                        ps.setLong(1, groupId);
                        ps.setLong(2, successor);
                        ps.executeUpdate();
                    }
                }

                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM t_group_member WHERE group_id = ? AND user_id = ?")) {
                    ps.setLong(1, groupId);
                    ps.setLong(2, userId);
                    ps.executeUpdate();
                }
                conn.commit();
                return role == 2 ? 1 : 0;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(oldAutoCommit);
            }
        }
    }

    public void delete(long groupId) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM t_group_member WHERE group_id = ?")) {
                    ps.setLong(1, groupId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM t_group WHERE id = ?")) {
                    ps.setLong(1, groupId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public List<Long> memberIds(long groupId) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT user_id FROM t_group_member WHERE group_id = ? ORDER BY joined_at, id")) {
            ps.setLong(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    public List<Group> listForUser(long userId) throws SQLException {
        String sql = "SELECT g.id, g.name, g.owner_id, g.anonymous_enabled FROM t_group g "
                + "JOIN t_group_member m ON m.group_id = g.id WHERE m.user_id = ? ORDER BY g.id";
        List<Group> groups = new ArrayList<>();
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    groups.add(map(rs));
                }
            }
        }
        return groups;
    }

    public void setAnonymousEnabled(long groupId, boolean enabled) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE t_group SET anonymous_enabled = ? WHERE id = ?")) {
            ps.setBoolean(1, enabled);
            ps.setLong(2, groupId);
            ps.executeUpdate();
        }
    }

    /** 群主退出时把群转给最早加入的成员。 */
    public void transferOwner(long groupId, long newOwnerId) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            boolean oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE t_group SET owner_id = ? WHERE id = ?")) {
                    ps.setLong(1, newOwnerId);
                    ps.setLong(2, groupId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE t_group_member SET role = 2 WHERE group_id = ? AND user_id = ?")) {
                    ps.setLong(1, groupId);
                    ps.setLong(2, newOwnerId);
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

    private Group map(ResultSet rs) throws SQLException {
        Group group = new Group();
        group.id = rs.getLong("id");
        group.name = rs.getString("name");
        group.ownerId = rs.getLong("owner_id");
        group.anonymousEnabled = rs.getBoolean("anonymous_enabled");
        return group;
    }
}
