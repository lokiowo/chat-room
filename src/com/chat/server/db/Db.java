package com.chat.server.db;

import com.chat.common.util.Config;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 数据库连接入口。M0 阶段不引入连接池。
 */
public final class Db {

    private Db() {
    }

    public static void init() {
        Config.load();
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("缺少 MySQL 驱动，请确认 lib/ 下有 mysql-connector-j", e);
        }
        DriverManager.setLoginTimeout(3);
    }

    public static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(
                Config.get("db.url", ""),
                Config.get("db.user", "root"),
                Config.get("db.password", ""));
    }

    /** 1 秒内能否完成 SELECT 1，用于健康检查。 */
    public static boolean isAlive() {
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(1);
            stmt.execute("SELECT 1");
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
