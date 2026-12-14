package com.chat.server.media;

import com.chat.common.util.Config;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * 媒体落盘存储。上传先写 .part 临时文件，校验内容签名后按用户与年月归档。
 * 数据库只保存相对路径，例如 uploads/12/202612/9f3c.png；路径里的用户 ID 用于归属校验。
 */
public final class MediaStore {

    public static final long MAX_BYTES = 10L * 1024 * 1024;

    private static final long TEMP_TTL_MS = 60L * 60 * 1000;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

    private static final Map<String, String> MIME_TO_EXT = Map.of(
            "image/png", "png",
            "image/jpeg", "jpg",
            "image/gif", "gif",
            "image/webp", "webp",
            "audio/wav", "wav",
            "audio/x-wav", "wav",
            "audio/wave", "wav");
    private static final Map<String, String> EXT_TO_MIME = Map.of(
            "png", "image/png",
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "gif", "image/gif",
            "webp", "image/webp",
            "wav", "audio/wav");
    private static final Set<String> IMAGE_EXT = Set.of("png", "jpg", "jpeg", "gif", "webp");

    private final Path root;
    private final Path tempDir;
    private final String publicPrefix;
    private final Map<String, Upload> uploads = new ConcurrentHashMap<>();
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "media-cleaner");
        thread.setDaemon(true);
        return thread;
    });

    public MediaStore() {
        this(Config.get("upload.dir", "uploads"));
    }

    public MediaStore(String dir) {
        String normalized = dir.replace('\\', '/');
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isBlank()) {
            throw new IllegalStateException("upload.dir 不能为空");
        }
        this.publicPrefix = normalized;
        this.root = Path.of(normalized).toAbsolutePath().normalize();
        this.tempDir = root.resolve(".tmp");
        try {
            Files.createDirectories(tempDir);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建上传目录: " + tempDir, e);
        }
        // 启动先清一次，之后每 10 分钟扫描残留的 .part
        sweepTemp();
        cleaner.scheduleAtFixedRate(this::sweepTemp, 10, 10, TimeUnit.MINUTES);
    }

    /** 一次上传会话。只被所属连接读写，不需要额外同步。 */
    public static final class Upload {
        public final String id;
        public final long userId;
        public final long declared;
        private final Path temp;
        private final String ext;
        private long written;

        private Upload(String id, long userId, Path temp, String ext, long declared) {
            this.id = id;
            this.userId = userId;
            this.temp = temp;
            this.ext = ext;
            this.declared = declared;
        }
    }

    public Upload begin(long userId, String name, String mime, long size) {
        if (size <= 0) {
            throw new MediaException("文件为空");
        }
        if (size > MAX_BYTES) {
            throw new MediaException("单个文件不能超过 10MB");
        }
        String ext = resolveExt(name, mime);
        String id = UUID.randomUUID().toString();
        Path temp = tempDir.resolve(id + ".part");
        try {
            Files.write(temp, new byte[0], StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new MediaException("创建临时文件失败");
        }
        Upload upload = new Upload(id, userId, temp, "jpeg".equals(ext) ? "jpg" : ext, size);
        uploads.put(id, upload);
        return upload;
    }

    public void append(Upload upload, byte[] chunk) {
        if (upload == null) {
            throw new MediaException("没有进行中的上传");
        }
        if (chunk == null || chunk.length == 0) {
            return;
        }
        if (upload.written + chunk.length > upload.declared) {
            throw new MediaException("上传内容超过声明大小");
        }
        try {
            Files.write(upload.temp, chunk, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new MediaException("写入文件失败");
        }
        upload.written += chunk.length;
    }

    /** 校验字节数、文件签名后归档，返回数据库里保存的相对路径。 */
    public String finish(Upload upload) {
        if (upload == null) {
            throw new MediaException("没有进行中的上传");
        }
        uploads.remove(upload.id);
        if (upload.written != upload.declared) {
            deleteQuietly(upload.temp);
            throw new MediaException("上传不完整");
        }
        if (!signatureMatches(upload.temp, upload.ext)) {
            deleteQuietly(upload.temp);
            throw new MediaException("文件内容与类型不符");
        }
        String month = MONTH.format(LocalDate.now());
        Path dir = root.resolve(String.valueOf(upload.userId)).resolve(month);
        String fileName = UUID.randomUUID().toString().replace("-", "") + "." + upload.ext;
        try {
            Files.createDirectories(dir);
            Files.move(upload.temp, dir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            deleteQuietly(upload.temp);
            throw new MediaException("保存文件失败");
        }
        return publicPrefix + "/" + upload.userId + "/" + month + "/" + fileName;
    }

    public void abort(Upload upload) {
        if (upload == null) {
            return;
        }
        uploads.remove(upload.id);
        deleteQuietly(upload.temp);
    }

    /** 只接受 uploads/用户ID/年月/文件名 形式，越界或不存在都返回 null。 */
    public Path resolve(String stored) {
        String[] parts = parse(stored);
        if (parts == null) {
            return null;
        }
        Path path = root.resolve(parts[0]).resolve(parts[1]).resolve(parts[2]).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            return null;
        }
        return path;
    }

    /** 从路径解析上传者，非法路径返回 null。 */
    public Long ownerOf(String stored) {
        String[] parts = parse(stored);
        if (parts == null) {
            return null;
        }
        try {
            return Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String[] parse(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        String normalized = stored.replace('\\', '/');
        if (normalized.contains("..") || normalized.startsWith("/")) {
            return null;
        }
        String prefix = publicPrefix + "/";
        if (!normalized.startsWith(prefix)) {
            return null;
        }
        String[] parts = normalized.substring(prefix.length()).split("/");
        if (parts.length != 3) {
            return null;
        }
        if (!parts[0].matches("\\d{1,20}") || !parts[1].matches("\\d{6}")) {
            return null;
        }
        if (!parts[2].matches("[A-Za-z0-9-]+\\.[A-Za-z0-9]{2,4}")) {
            return null;
        }
        return parts;
    }

    /** 消息类型与文件扩展名必须匹配：图片不能挂 wav，语音必须是 wav。 */
    public boolean matches(String stored, String kind) {
        Path path = resolve(stored);
        if (path == null) {
            return false;
        }
        String ext = extension(path.getFileName().toString());
        return switch (kind) {
            case "image", "doodle" -> IMAGE_EXT.contains(ext);
            case "voice" -> "wav".equals(ext);
            default -> false;
        };
    }

    /**
     * 把已上传的图片复制成独立头像文件：最长边 256、统一 PNG。
     * 这样原图即使来自私聊消息也不会因「被设为头像」而向所有登录用户开放。
     */
    public String makeAvatar(long userId, String sourcePath) {
        Long owner = ownerOf(sourcePath);
        Path source = resolve(sourcePath);
        if (owner == null || owner != userId || source == null) {
            throw new MediaException("头像必须是本人上传的图片");
        }
        BufferedImage image = readAvatar(source);
        if (image == null) {
            throw new MediaException("头像仅支持 PNG/JPEG/GIF");
        }
        BufferedImage scaled = scaleAvatar(image, 256);
        try {
            String month = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
            Path dir = root.resolve(String.valueOf(userId)).resolve(month);
            Files.createDirectories(dir);
            String name = "avatar-" + UUID.randomUUID().toString().replace("-", "") + ".png";
            Path target = dir.resolve(name);
            ImageIO.write(scaled, "png", target.toFile());
            return publicPrefix + "/" + userId + "/" + month + "/" + name;
        } catch (IOException e) {
            throw new MediaException("头像保存失败");
        }
    }

    /** 先读图片尺寸再解码，避免超大图片撑爆堆内存。 */
    private static BufferedImage readAvatar(Path source) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(source.toFile())) {
            if (stream == null) {
                return null;
            }
            ImageReader reader = ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    return null;
                }
                if ((long) width * height > 40_000_000L) {
                    throw new MediaException("图片尺寸过大");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (java.util.NoSuchElementException e) {
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private static BufferedImage scaleAvatar(BufferedImage source, int max) {
        int width = source.getWidth();
        int height = source.getHeight();
        double ratio = Math.min(1.0, (double) max / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * ratio));
        int targetHeight = Math.max(1, (int) Math.round(height * ratio));
        BufferedImage target = new BufferedImage(targetWidth, targetHeight,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = target.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        g.dispose();
        return target;
    }

    public String mimeOf(String stored) {        Path path = resolve(stored);
        if (path == null) {
            return "application/octet-stream";
        }
        return EXT_TO_MIME.getOrDefault(extension(path.getFileName().toString()), "application/octet-stream");
    }

    private String resolveExt(String name, String mime) {
        String ext = mime == null ? null : MIME_TO_EXT.get(mime.toLowerCase(Locale.ROOT));
        if (ext == null && name != null) {
            String suffix = extension(name);
            if (EXT_TO_MIME.containsKey(suffix)) {
                ext = suffix;
            }
        }
        if (ext == null) {
            throw new MediaException("只支持 png/jpg/jpeg/gif/webp/wav");
        }
        return ext;
    }

    /** 读文件头判断真实类型，防止把任意内容改成图片扩展名上传。 */
    private boolean signatureMatches(Path file, String ext) {
        byte[] header;
        try (InputStream in = Files.newInputStream(file)) {
            header = in.readNBytes(12);
        } catch (IOException e) {
            return false;
        }
        return switch (ext) {
            case "png" -> header.length >= 8
                    && (header[0] & 0xFF) == 0x89 && header[1] == 'P' && header[2] == 'N'
                    && header[3] == 'G' && header[4] == 0x0D && header[5] == 0x0A
                    && header[6] == 0x1A && header[7] == 0x0A;
            case "jpg" -> header.length >= 3
                    && (header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8
                    && (header[2] & 0xFF) == 0xFF;
            case "gif" -> header.length >= 4
                    && header[0] == 'G' && header[1] == 'I' && header[2] == 'F' && header[3] == '8';
            case "webp" -> header.length >= 12
                    && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                    && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P';
            case "wav" -> header.length >= 12
                    && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                    && header[8] == 'W' && header[9] == 'A' && header[10] == 'V' && header[11] == 'E';
            default -> false;
        };
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 清理一小时前没写完就断开的临时文件。 */
    private void sweepTemp() {
        long deadline = System.currentTimeMillis() - TEMP_TTL_MS;
        try (Stream<Path> files = Files.list(tempDir)) {
            files.filter(path -> path.getFileName().toString().endsWith(".part"))
                    .filter(path -> uploads.values().stream()
                            .noneMatch(upload -> upload.temp.equals(path)))
                    .filter(path -> {
                        try {
                            return Files.getLastModifiedTime(path).toMillis() < deadline;
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .forEach(MediaStore::deleteQuietly);
        } catch (IOException ignored) {
            // 清理失败不影响上传
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件残留由下次清理兜底
        }
    }

    /** 媒体相关的可预期失败，调用方统一映射为 1009。 */
    public static final class MediaException extends RuntimeException {
        public MediaException(String message) {
            super(message);
        }
    }
}
