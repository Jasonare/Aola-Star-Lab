package com.aola.lab;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FileStoreVideoTest {
    private static final long LIMIT = 500L * 1024 * 1024;
    private static final byte[] MP4_BOXES = {0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4,
            0, 0, 0, 9, 'm', 'd', 'a', 't', 5, 0, 0, 0, 8, 'm', 'o', 'o', 'v'};

    @TempDir
    Path directory;

    private FileStore store() throws Exception {
        return new FileStore(directory.resolve("uploads").toString(), directory.resolve("videos").toString(),
                false, "", "", "", "", false);
    }

    @Test
    void originalAbove500MbIsAcceptedWhenOutputFits() throws Exception {
        Path original = directory.resolve("original.mp4");
        try (var file = new RandomAccessFile(original.toFile(), "rw")) {
            file.write(MP4_BOXES);
            file.writeInt(0); // A free box extending to the end of the file.
            file.writeBytes("free");
            file.setLength(LIMIT + 1);
        }
        MultipartFile upload = mock(MultipartFile.class);
        when(upload.getOriginalFilename()).thenReturn("original.mp4");
        when(upload.getSize()).thenReturn(LIMIT + 1);
        when(upload.getInputStream()).thenAnswer(invocation -> Files.newInputStream(original));
        doAnswer(invocation -> {
            Files.move(original, invocation.<File>getArgument(0).toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return null;
        }).when(upload).transferTo(any(File.class));

        FileStore store = spy(store());
        doReturn(60.0).when(store).probeVideoDurationSeconds(any(Path.class));
        Process process = mock(Process.class);
        when(process.waitFor(500, TimeUnit.MILLISECONDS)).thenReturn(true);
        byte[] compressed = {1, 2, 3};
        doAnswer(invocation -> {
            assertThat(Files.size(invocation.getArgument(0))).isEqualTo(LIMIT + 1);
            Files.write(invocation.getArgument(1), compressed);
            return process;
        }).when(store).startVideoTranscode(any(), any());

        FileStore.Stored result = store.save(upload, "video");
        assertThat(result.type()).isEqualTo("video/mp4");
        assertThat(Files.readAllBytes(store.load(result.key()).getFile().toPath())).isEqualTo(compressed);
        assertThat(directory.resolve("videos").toFile().list()).containsExactly(result.key().substring(6));
    }

    @Test
    void oversizedOutputStopsActiveTranscodeAndLeavesNoFiles() throws Exception {
        FileStore store = spy(store());
        doReturn(60.0).when(store).probeVideoDurationSeconds(any(Path.class));
        Process process = mock(Process.class);
        when(process.waitFor(500, TimeUnit.MILLISECONDS)).thenReturn(false, true);
        when(process.isAlive()).thenReturn(true);
        when(process.destroyForcibly()).thenReturn(process);
        when(process.onExit()).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(process));
        doAnswer(invocation -> {
            try (var file = new RandomAccessFile(invocation.<Path>getArgument(1).toFile(), "rw")) {
                file.setLength(LIMIT + 1);
            }
            return process;
        }).when(store).startVideoTranscode(any(), any());

        var original = new MockMultipartFile("files", "original.mp4", "video/mp4", MP4_BOXES);
        assertThatThrownBy(() -> store.save(original, "video"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("压缩后的视频超过500MB");
        verify(process).destroyForcibly();
        assertThat(directory.resolve("videos").toFile().list()).isEmpty();
    }

    @Test
    void failedEncoderDoesNotPublishPartialOutput() throws Exception {
        FileStore store = spy(store());
        doReturn(60.0).when(store).probeVideoDurationSeconds(any(Path.class));
        Process process = mock(Process.class);
        when(process.waitFor(500, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(process.exitValue()).thenReturn(1);
        doAnswer(invocation -> {
            Files.write(invocation.getArgument(1), MP4_BOXES);
            return process;
        }).when(store).startVideoTranscode(any(), any());
        var original = new MockMultipartFile("files", "original.mp4", "video/mp4", MP4_BOXES);
        assertThatThrownBy(() -> store.save(original, "video"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("视频压缩失败");
        assertThat(directory.resolve("videos").toFile().list()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"1280x720,854,480", "720x1280,480,854", "320x180,320,180"})
    void realFfmpegPreservesOrientationAndDoesNotUpscale(String inputSize, int width, int height) throws Exception {
        assumeTrue(isAvailable("ffmpeg") && isAvailable("ffprobe"), "FFmpeg and FFprobe are optional test tools");
        Path original = directory.resolve("original.mp4");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=size=" + inputSize + ":rate=10",
                "-f", "lavfi", "-i", "sine=frequency=440", "-t", "0.3", "-c:v", "mpeg4", "-c:a", "aac",
                original.toString());
        FileStore store = spy(store());
        doReturn(60.0).when(store).probeVideoDurationSeconds(any(Path.class));
        var upload = new MockMultipartFile("files", "original.mp4", "video/mp4", Files.readAllBytes(original));
        Path encoded = store.load(store.save(upload, "video").key()).getFile().toPath();
        String streams = run("ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height",
                "-of", "default=noprint_wrappers=1", encoded.toString());
        assertThat(streams).contains("codec_name=h264", "codec_name=aac", "width=" + width, "height=" + height);
        assertThat(encoded.toFile().length()).isLessThanOrEqualTo(LIMIT);
    }

    @Test
    void realFfmpegRejectsVideosShorterThan30Seconds() throws Exception {
        assumeTrue(isAvailable("ffmpeg") && isAvailable("ffprobe"), "FFmpeg and FFprobe are optional test tools");
        Path shortVideo = directory.resolve("short.mp4");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=size=64x64:rate=1",
                "-t", "29", "-c:v", "mpeg4", shortVideo.toString());
        Path longVideo = directory.resolve("long.mp4");
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=size=64x64:rate=1",
                "-t", "31", "-c:v", "mpeg4", longVideo.toString());
        FileStore store = store();

        assertThat(store.probeVideoDurationSeconds(longVideo)).isGreaterThanOrEqualTo(30.0);
        var upload = new MockMultipartFile("files", "short.mp4", "video/mp4", Files.readAllBytes(shortVideo));
        assertThatThrownBy(() -> store.save(upload, "video"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("视频时长不能低于30秒");
        assertThat(directory.resolve("videos").toFile().list()).isEmpty();
    }

    private boolean isAvailable(String executable) throws Exception {
        try {
            run(executable, "-version");
            return true;
        } catch (java.io.IOException exception) {
            return false;
        }
    }

    private String run(String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(process.exitValue()).withFailMessage(output).isZero();
            return output;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
