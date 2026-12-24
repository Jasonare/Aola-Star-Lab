package com.aola.lab;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Date;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.auth.COSCredentials;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectInputStream;
import com.qcloud.cos.model.GetObjectRequest;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.model.PutObjectRequest;
import com.qcloud.cos.region.Region;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileStore {
    public record Stored(String key, String type) {
    }

    private final Path root;
    private final Path videoRoot;
    private final COSClient cosClient;
    private final String bucket;
    private final boolean imageCosRequired;

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(FileStore.class);
    private final java.util.concurrent.Semaphore coverSlots = new java.util.concurrent.Semaphore(2);
    private static final long MAX_COMPRESSED_VIDEO_SIZE = 500L * 1024 * 1024;
    private static final long MAX_ORIGINAL_VIDEO_SIZE = 5L * 1024 * 1024 * 1024;
    private static final double MIN_VIDEO_DURATION_SECONDS = 30.0;
    private final java.util.concurrent.Semaphore transcodeSlots = new java.util.concurrent.Semaphore(2);

    /** 计算上传文件的 MD5（小写十六进制），用于视频去重。 */
    public String md5(MultipartFile file) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            try (InputStream in = file.getInputStream()) {
                byte[] buffer = new byte[1024 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("MD5 算法不可用", exception);
        }
    }

    @Value("${app.ffmpeg-path:ffmpeg}")
    private String ffmpegPath = "ffmpeg";

    @Value("${app.ffprobe-path:ffprobe}")
    private String ffprobePath = "ffprobe";

    @Autowired
    public FileStore(@Value("${app.storage}") String location,
            @Value("${app.video-storage:./data/vedios}") String videoLocation,
            @Value("${app.cos.enabled:false}") boolean cosEnabled,
            @Value("${app.cos.bucket:aola-star-hub-1350639287}") String bucket,
            @Value("${app.cos.region:ap-shanghai}") String region,
            @Value("${app.cos.secret-id:}") String secretId,
            @Value("${app.cos.secret-key:}") String secretKey,
            @Value("${app.cos.image-required:true}") boolean imageCosRequired) throws IOException {
        this(location, videoLocation, cosEnabled, bucket, region, secretId, secretKey, imageCosRequired, null);
    }

    FileStore(String location, String videoLocation, boolean cosEnabled, String bucket, String region,
            String secretId, String secretKey, boolean imageCosRequired, COSClient suppliedClient) throws IOException {
        root = Paths.get(location).toAbsolutePath().normalize();
        Files.createDirectories(root);
        videoRoot = Paths.get(videoLocation).toAbsolutePath().normalize();
        Files.createDirectories(videoRoot);
        this.bucket = bucket;
        this.imageCosRequired = imageCosRequired;
        if (imageCosRequired && !cosEnabled) {
            throw new IllegalStateException("文章图片必须上传到 COS，请启用 app.cos.enabled 并配置访问凭据");
        }
        if (cosEnabled) {
            if (suppliedClient == null) {
                if (secretId.isBlank() || secretKey.isBlank()) {
                    throw new IllegalStateException("COS 已启用，但缺少 SecretId 或 SecretKey 配置");
                }
                COSCredentials credentials = new BasicCOSCredentials(secretId, secretKey);
                ClientConfig config = new ClientConfig(new Region(region));
                cosClient = new COSClient(credentials, config);
            } else {
                cosClient = suppliedClient;
            }
        } else {
            cosClient = null;
        }
    }

    @PreDestroy
    public void close() {
        if (cosClient != null) {
            cosClient.shutdown();
        }
    }

    private boolean isCosKey(String key) {
        return key != null && key.startsWith("cos/") && key.length() > 4;
    }

    static String objectKey(String id, String extension) {
        return id + (extension.isEmpty() ? "" : "." + extension);
    }

    public Stored save(MultipartFile file, String category) throws IOException {
        long maxSize = switch (category) {
            case "video" -> MAX_ORIGINAL_VIDEO_SIZE;
            case "cover", "guide-image", "group-avatar" -> 2L * 1024 * 1024;
            case "resource" -> 5L * 1024 * 1024 * 1024;
            default -> 100L * 1024 * 1024;
        };
        if (file == null || file.isEmpty() || file.getSize() > maxSize) {
            throw new IllegalArgumentException(category.equals("video")
                    ? "原始视频为空或超过5GB，无法处理" : "文件为空或超过" + formatSize(maxSize));
        }
        String original = Optional.ofNullable(file.getOriginalFilename()).orElse("").toLowerCase(Locale.ROOT);
        String ext = original.contains(".") ? original.substring(original.lastIndexOf('.') + 1) : "";
        if (original.contains("/") || original.contains("\\") || original.length() > 200) {
            throw new IllegalArgumentException("文件名无效");
        }
        byte[] head;
        try (InputStream in = file.getInputStream()) {
            head = in.readNBytes(16);
        }
        String detectedImageType = detectImageType(head);
        boolean groupAvatar = category.equals("group-avatar");
        boolean guideImage = category.equals("guide-image");
        boolean imageUpload = category.equals("image") || category.equals("cover") || guideImage || groupAvatar;
        if (imageUpload && detectedImageType != null) {
            ext = switch (detectedImageType) {
                case "image/png" -> "png";
                case "image/jpeg" -> "jpg";
                case "image/webp" -> "webp";
                default -> ext;
            };
        }
        boolean validMp4 = !imageUpload && ext.equals("mp4") && hasValidMp4Structure(file);
        // 图片类型依据内容签名识别，避免文件扩展名和真实格式不同导致误拒。
        String type = imageUpload ? detectedImageType : switch (ext) {
            case "png" -> "image/png".equals(detectedImageType) ? "image/png" : null;
            case "jpg", "jpeg" -> "image/jpeg".equals(detectedImageType) ? "image/jpeg" : null;
            case "webp" -> "image/webp".equals(detectedImageType) ? "image/webp" : null;
            case "mp4" -> validMp4 && head.length >= 12 && head[4] == 'f' && head[5] == 't'
                    && head[6] == 'y' && head[7] == 'p' ? "video/mp4" : null;
            case "pdf" -> starts(head, new int[]{37, 80, 68, 70, 45}) ? "application/pdf" : null;
            case "zip" -> starts(head, new int[]{80, 75, 3, 4}) || starts(head, new int[]{80, 75, 5, 6})
                    ? "application/zip" : null;
            case "apk" -> starts(head, new int[]{80, 75, 3, 4}) || starts(head, new int[]{80, 75, 5, 6})
                    ? "application/vnd.android.package-archive" : null;
            case "exe" -> starts(head, new int[]{77, 90}) ? "application/octet-stream" : null;
            default -> null;
        };
        if (type == null || (imageUpload && !type.startsWith("image/"))
                || (category.equals("video") && !type.equals("video/mp4"))) {
            throw new IllegalArgumentException("不支持的文件类型或文件内容不匹配");
        }
        if (category.equals("video")) {
            return saveVideo(file);
        }
        String id = UUID.randomUUID().toString();
        boolean useCos = cosClient != null
                && (category.equals("image") || category.equals("resource") || guideImage || groupAvatar);
        if (category.equals("image") && imageCosRequired && !useCos) {
            throw new IllegalStateException("文章图片必须上传到 COS，当前 COS 客户端不可用");
        }
        String objectKey = objectKey(id, ext);
        String key = useCos ? "cos/" + objectKey : id;
        if (!useCos) {
            Path target = root.resolve(key);
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target);
            }
        } else {
            ObjectMetadata metadata = new ObjectMetadata();
            metadata.setContentLength(file.getSize());
            metadata.setContentType(type);
            if (category.equals("image")) {
                metadata.setCacheControl("public, max-age=31536000, immutable");
            } else if (guideImage || groupAvatar) {
                metadata.setCacheControl("private, max-age=300");
            }
            try (InputStream in = file.getInputStream()) {
                cosClient.putObject(new PutObjectRequest(bucket, objectKey, in, metadata));
            }
        }
        return new Stored(key, type);
    }

    private Stored saveVideo(MultipartFile file) throws IOException {
        boolean acquired = false;
        Path source = null;
        Path output = null;
        Process process = null;
        try {
            acquired = transcodeSlots.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS);
            if (!acquired) {
                throw new IllegalArgumentException("当前视频处理人数较多，请稍后重试");
            }
            source = Files.createTempFile(videoRoot, ".upload-", ".mp4");
            output = Files.createTempFile(videoRoot, ".transcode-", ".mp4");
            file.transferTo(source.toFile());
            if (probeVideoDurationSeconds(source) < MIN_VIDEO_DURATION_SECONDS) {
                throw new IllegalArgumentException("视频时长不能低于30秒");
            }
            try {
                process = startVideoTranscode(source, output);
            } catch (IOException exception) {
                LOGGER.warn("无法启动视频转码进程", exception);
                throw new IllegalArgumentException("服务器无法启动 FFmpeg，请联系管理员", exception);
            }
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(30);
            while (!process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                checkCompressedVideoSize(output);
                if (System.nanoTime() - deadline >= 0) {
                    throw new IllegalArgumentException("视频压缩超时，请尝试较短的视频");
                }
            }
            checkCompressedVideoSize(output);
            if (process.exitValue() != 0 || Files.size(output) == 0) {
                throw new IllegalArgumentException("视频压缩失败，请检查视频文件和服务器 FFmpeg 配置");
            }
            String finalObjectKey = UUID.randomUUID() + ".mp4";
            Files.move(output, videoRoot.resolve(finalObjectKey));
            return new Stored("video/" + finalObjectKey, "video/mp4");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("视频压缩已中断，请重试", exception);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
            deleteVideoTemp(source);
            deleteVideoTemp(output);
            if (acquired) {
                transcodeSlots.release();
            }
        }
    }

    Process startVideoTranscode(Path source, Path output) throws IOException {
        return new ProcessBuilder(ffmpegPath, "-nostdin", "-hide_banner", "-loglevel", "error", "-xerror",
                "-protocol_whitelist", "file", "-f", "mov", "-enable_drefs", "0", "-threads", "2",
                "-i", source.toString(), "-map", "0:V:0", "-map", "0:a:0?", "-sn", "-dn",
                "-filter_threads", "1", "-vf",
                "scale=w='if(gte(iw,ih),min(854,iw),min(480,iw))':h='if(gte(iw,ih),min(480,ih),min(854,ih))'"
                        + ":force_original_aspect_ratio=decrease:force_divisible_by=2",
                "-af", "aresample=async=1:first_pts=0",
                "-c:v", "libx264", "-threads:v", "2", "-preset", "veryfast", "-crf", "27", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "96k", "-avoid_negative_ts", "make_zero", "-movflags", "+faststart", "-y", output.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    /** 使用 ffprobe 读取视频时长（秒）。 */
    double probeVideoDurationSeconds(Path source) throws IOException {
        Process process = null;
        try {
            try {
                process = new ProcessBuilder(ffprobePath, "-v", "error", "-show_entries", "format=duration",
                        "-of", "default=noprint_wrappers=1:nokey=1", source.toString())
                        .redirectErrorStream(true)
                        .start();
            } catch (IOException exception) {
                LOGGER.warn("无法启动视频时长检测进程", exception);
                throw new IllegalArgumentException("服务器无法读取视频时长，请联系管理员", exception);
            }
            if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new IllegalArgumentException("读取视频时长超时，请检查视频文件");
            }
            String output = new String(process.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            String firstLine = output.lines().findFirst().orElse("").trim();
            if (process.exitValue() != 0 || firstLine.isEmpty() || "N/A".equalsIgnoreCase(firstLine)) {
                LOGGER.warn("读取视频时长失败：exit={}，output={}", process.exitValue(), output);
                throw new IllegalArgumentException("无法读取视频时长，请上传可正常播放的 MP4 视频");
            }
            try {
                double seconds = Double.parseDouble(firstLine);
                if (!Double.isFinite(seconds) || seconds < 0) {
                    throw new NumberFormatException();
                }
                return seconds;
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("无法读取视频时长，请上传可正常播放的 MP4 视频", exception);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("视频时长检测已中断，请重试", exception);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private void checkCompressedVideoSize(Path output) throws IOException {
        if (Files.size(output) > MAX_COMPRESSED_VIDEO_SIZE) {
            throw new IllegalArgumentException("压缩后的视频超过500MB，请缩短视频后重试");
        }
    }

    private void deleteVideoTemp(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException exception) {
                LOGGER.warn("清理视频临时文件失败", exception);
            }
        }
    }

    private String detectImageType(byte[] head) {
        if (starts(head, new int[]{137, 80, 78, 71, 13, 10, 26, 10})) {
            return "image/png";
        }
        if (starts(head, new int[]{255, 216, 255})) {
            return "image/jpeg";
        }
        if (head.length >= 12 && starts(head, new int[]{82, 73, 70, 70})
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private String formatSize(long bytes) {
        return bytes >= 1024L * 1024 * 1024
                ? (bytes / (1024L * 1024 * 1024)) + "GB"
                : (bytes / (1024L * 1024)) + "MB";
    }

    private boolean hasValidMp4Structure(MultipartFile file) throws IOException {
        boolean hasMovie = false;
        boolean hasMedia = false;
        boolean firstBox = true;
        long remaining = file.getSize();
        try (DataInputStream input = new DataInputStream(file.getInputStream())) {
            while (remaining >= 8) {
                long size = Integer.toUnsignedLong(input.readInt());
                byte[] typeBytes = input.readNBytes(4);
                if (typeBytes.length != 4) {
                    return false;
                }
                remaining -= 8;
                String boxType = new String(typeBytes, java.nio.charset.StandardCharsets.US_ASCII);
                long headerSize = 8;
                if (size == 1) {
                    if (remaining < 8) {
                        return false;
                    }
                    size = input.readLong();
                    remaining -= 8;
                    headerSize = 16;
                } else if (size == 0) {
                    size = remaining + headerSize;
                }
                if (size < headerSize || size - headerSize > remaining) {
                    return false;
                }
                if ((firstBox && !"ftyp".equals(boxType)) || ("ftyp".equals(boxType) && headerSize != 8)) {
                    return false;
                }
                firstBox = false;
                hasMovie |= "moov".equals(boxType);
                hasMedia |= "mdat".equals(boxType);
                long payload = size - headerSize;
                input.skipNBytes(payload);
                remaining -= payload;
            }
            return remaining == 0 && hasMovie && hasMedia;
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private boolean starts(byte[] data, int[] signature) {
        if (data.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((data[i] & 255) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    public Optional<Stored> createVideoCover(String videoKey) {
        if (isCosKey(videoKey)) {
            return Optional.empty();
        }
        boolean acquired = false;
        Process process = null;
        Path temporary = null;
        try {
            acquired = coverSlots.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS);
            if (!acquired) {
                LOGGER.warn("截取视频首帧失败：处理队列繁忙");
                return Optional.empty();
            }
            Resource video = load(videoKey);
            temporary = Files.createTempFile(root, ".cover-", ".jpg");
            process = new ProcessBuilder(ffmpegPath, "-nostdin", "-hide_banner", "-loglevel", "error",
                    "-protocol_whitelist", "file", "-f", "mov", "-enable_drefs", "0", "-threads", "1", "-i",
                    video.getFile().getAbsolutePath(), "-map", "0:V:0", "-frames:v", "1",
                    "-filter_threads", "1", "-vf", "scale=640:640:force_original_aspect_ratio=decrease:force_divisible_by=2",
                    "-threads", "1", "-c:v", "mjpeg", "-q:v", "5", "-f", "image2", "-update", "1",
                    "-y", temporary.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0
                    || Files.size(temporary) == 0 || Files.size(temporary) > 2L * 1024 * 1024) {
                LOGGER.warn("截取视频首帧失败：无法解码视频或处理超时");
                return Optional.empty();
            }
            String key = UUID.randomUUID().toString();
            Files.move(temporary, root.resolve(key));
            return Optional.of(new Stored(key, "image/jpeg"));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException | IllegalArgumentException exception) {
            LOGGER.warn("截取视频首帧失败，请检查 FFmpeg 配置和视频文件：{}", exception.getMessage());
            return Optional.empty();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (acquired) {
                coverSlots.release();
            }
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    LOGGER.warn("清理临时视频封面失败", exception);
                }
            }
        }
    }

    public Resource load(String key) {
        if (isCosKey(key) && cosClient != null) {
            String objectKey = key.substring(4);
            try {
                long length = cosClient.getObjectMetadata(bucket, objectKey).getContentLength();
                return new CosResource(cosClient, bucket, objectKey, length, -1, -1);
            } catch (CosServiceException e) {
                if (e.getStatusCode() == 404) {
                    throw new IllegalArgumentException("文件不存在", e);
                }
                throw e;
            }
        }
        if (key != null && key.matches("video/[0-9a-f-]{36}\\.mp4")) {
            Path videoPath = videoRoot.resolve(key.substring(6)).normalize();
            if (!videoPath.getParent().equals(videoRoot)
                    || !Files.isRegularFile(videoPath, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("文件不存在");
            }
            return new FileSystemResource(videoPath);
        }
        if (key == null || !key.matches("[0-9a-f-]{36}")) {
            throw new IllegalArgumentException("文件不存在");
        }
        Path path = root.resolve(key).normalize();
        if (!path.getParent().equals(root) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("文件不存在");
        }
        return new FileSystemResource(path);
    }

    Resource range(Resource source, long start, long end) {
        if (source instanceof CosResource cos) {
            return new CosResource(cos.client, cos.bucket, cos.key, end - start + 1, start, end);
        }
        return new RangeResource(source, start, end);
    }

    private static final class CosResource extends AbstractResource {
        private final COSClient client;
        private final String bucket;
        private final String key;
        private final long length;
        private final long rangeStart;
        private final long rangeEnd;

        private CosResource(COSClient client, String bucket, String key, long length, long rangeStart, long rangeEnd) {
            this.client = client;
            this.bucket = bucket;
            this.key = key;
            this.length = length;
            this.rangeStart = rangeStart;
            this.rangeEnd = rangeEnd;
        }

        @Override
        public String getDescription() {
            return "COS object " + bucket + "/" + key;
        }

        @Override
        public boolean exists() {
            return true;
        }

        @Override
        public long contentLength() {
            return length;
        }

        @Override
        public InputStream getInputStream() {
            GetObjectRequest request = new GetObjectRequest(bucket, key);
            if (rangeStart >= 0) {
                request.setRange(rangeStart, rangeEnd);
            }
            COSObject object = client.getObject(request);
            COSObjectInputStream stream = object.getObjectContent();
            return new InputStream() {
                private boolean closed;
                private boolean completed;

                @Override
                public int read() throws IOException {
                    int value = stream.read();
                    completed = value < 0;
                    return value;
                }

                @Override
                public int read(byte[] bytes, int offset, int count) throws IOException {
                    int read = stream.read(bytes, offset, count);
                    completed = read < 0;
                    return read;
                }

                @Override
                public void close() throws IOException {
                    if (!closed) {
                        closed = true;
                        if (completed) {
                            stream.close();
                        } else {
                            stream.abort();
                        }
                    }
                }
            };
        }
    }

    private static final class RangeResource extends AbstractResource {
        private final Resource source;
        private final long start;
        private final long length;

        private RangeResource(Resource source, long start, long end) {
            this.source = source;
            this.start = start;
            this.length = end - start + 1;
        }

        @Override
        public String getDescription() {
            return source.getDescription() + " range";
        }

        @Override
        public long contentLength() {
            return length;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            InputStream input = source.getInputStream();
            try {
                input.skipNBytes(start);
            } catch (IOException e) {
                input.close();
                throw e;
            }
            return new InputStream() {
                private long remaining = length;

                @Override
                public int read() throws IOException {
                    if (remaining == 0) {
                        return -1;
                    }
                    int value = input.read();
                    if (value >= 0) {
                        remaining--;
                    }
                    return value;
                }

                @Override
                public int read(byte[] bytes, int offset, int count) throws IOException {
                    if (remaining == 0) {
                        return -1;
                    }
                    int read = input.read(bytes, offset, (int) Math.min(count, remaining));
                    if (read > 0) {
                        remaining -= read;
                    }
                    return read;
                }

                @Override
                public void close() throws IOException {
                    input.close();
                }
            };
        }
    }

    public Optional<String> temporaryUrl(String key, int lifetimeSeconds) {
        if (!isCosKey(key) || cosClient == null || lifetimeSeconds <= 0) {
            return Optional.empty();
        }
        Date expiration = new Date(System.currentTimeMillis() + lifetimeSeconds * 1000L);
        return Optional.of(cosClient.generatePresignedUrl(bucket, key.substring(4), expiration).toString());
    }

    public void delete(String key) throws IOException {
        if (isCosKey(key) && cosClient != null) {
            cosClient.deleteObject(bucket, key.substring(4));
        } else if (key != null && key.matches("video/[0-9a-f-]{36}\\.mp4")) {
            Path videoPath = videoRoot.resolve(key.substring(6)).normalize();
            if (videoPath.getParent().equals(videoRoot)) {
                Files.deleteIfExists(videoPath);
            }
        } else if (key != null && key.matches("[0-9a-f-]{36}")) {
            Files.deleteIfExists(root.resolve(key));
        }
    }
}
