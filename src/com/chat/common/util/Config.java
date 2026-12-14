package com.chat.common.util;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 读取工作目录下的 config.properties。
 */
public final class Config {

    private static final Properties VALUES = new Properties();
    private static boolean loaded;

    private Config() {
    }

    public static synchronized void load() {
        if (loaded) {
            return;
        }
        Path path = Path.of("config.properties");
        if (!Files.exists(path)) {
            throw new IllegalStateException("找不到配置文件: " + path.toAbsolutePath());
        }
        try (Reader reader = new InputStreamReader(Files.newInputStream(path), StandardCharsets.UTF_8)) {
            VALUES.load(reader);
            loaded = true;
        } catch (IOException e) {
            throw new IllegalStateException("读取 config.properties 失败", e);
        }
    }

    public static String get(String key, String defaultValue) {
        load();
        return VALUES.getProperty(key, defaultValue);
    }

    public static int getInt(String key, int defaultValue) {
        String value = get(key, null);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return Integer.parseInt(value.trim());
    }
}
