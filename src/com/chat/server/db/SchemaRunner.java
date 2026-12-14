package com.chat.server.db;

import com.chat.common.util.Config;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 开发用建库工具：读取 sql/schema.sql 并执行，最后统计表数量。
 * 密码从 config.properties 读取，不出现在命令行里。
 */
public final class SchemaRunner {

    public static void main(String[] args) throws Exception {
        Path sqlFile = Path.of(args.length > 0 ? args[0] : "sql/schema.sql");
        if (!Files.exists(sqlFile)) {
            throw new IllegalStateException("找不到 SQL 文件: " + sqlFile.toAbsolutePath());
        }
        List<String> statements = split(Files.readString(sqlFile, StandardCharsets.UTF_8));

        Db.init();
        // 先连到服务器而不是具体库，否则库还没建时会直接报 Unknown database
        try (Connection conn = DriverManager.getConnection(
                serverUrl(Config.get("db.url", "")),
                Config.get("db.user", "root"),
                Config.get("db.password", ""));
             Statement stmt = conn.createStatement()) {
            for (String sql : statements) {
                stmt.execute(sql);
            }
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'chatroom'")) {
                rs.next();
                System.out.println("TABLES=" + rs.getInt(1));
            }
        }
        System.out.println("SCHEMA_OK statements=" + statements.size());
    }

    /** 去掉 URL 里的库名，只保留到端口。 */
    private static String serverUrl(String url) {
        int queryIndex = url.indexOf('?');
        String head = queryIndex >= 0 ? url.substring(0, queryIndex) : url;
        String tail = queryIndex >= 0 ? url.substring(queryIndex) : "";
        int slash = head.lastIndexOf('/');
        return head.substring(0, slash + 1) + tail;
    }

    /** 按分号切分语句，忽略 -- 注释与空行。本脚本不含存储过程，切分足够安全。 */
    private static List<String> split(String raw) {
        List<String> list = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        for (String line : raw.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            sb.append(line).append('\n');
            if (trimmed.endsWith(";")) {
                String sql = sb.toString().trim();
                list.add(sql.substring(0, sql.length() - 1));
                sb.setLength(0);
            }
        }
        return list;
    }
}
