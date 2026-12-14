package com.chat.server.dao;

import com.chat.server.db.Db;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 五子棋对局表访问。对局进行中以内存为准，这里做写穿持久化。
 */
public class GameDao {

    public long insert(String convKey, long blackId, long whiteId, long turnUserId) throws SQLException {
        String sql = "INSERT INTO t_game(conv_key, black_id, white_id, moves, state, turn_user_id) "
                + "VALUES(?, ?, ?, '[]', 0, ?)";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, convKey);
            ps.setLong(2, blackId);
            ps.setLong(3, whiteId);
            ps.setLong(4, turnUserId);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        }
        throw new SQLException("插入对局后未取到主键");
    }

    public void update(long id, String movesJson, int state, Long turnUserId, boolean finished)
            throws SQLException {
        String sql = "UPDATE t_game SET moves = ?, state = ?, turn_user_id = ?, "
                + "finished_at = IF(?, NOW(3), finished_at) WHERE id = ?";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, movesJson);
            ps.setInt(2, state);
            if (turnUserId == null) {
                ps.setNull(3, java.sql.Types.BIGINT);
            } else {
                ps.setLong(3, turnUserId);
            }
            ps.setInt(4, finished ? 1 : 0);
            ps.setLong(5, id);
            ps.executeUpdate();
        }
    }

    public void delete(long id) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM t_game WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }
}
