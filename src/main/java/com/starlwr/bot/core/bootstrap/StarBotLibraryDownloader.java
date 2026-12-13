package com.starlwr.bot.core.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * StarBot 依赖下载器
 */
public class StarBotLibraryDownloader {
    /**
     * 默认 Maven 仓库列表
     */
    public static final List<String> DEFAULT_REPOSITORIES = List.of(
            "https://mirrors.tencent.com/nexus/repository/maven-public",
            "https://maven.aliyun.com/repository/public",
            "https://repo1.maven.org/maven2");

    /**
     * 最大并行下载数
     */
    private static final int MAX_PARALLEL_DOWNLOADS = 8;

    /**
     * Maven 仓库地址列表
     */
    private final List<String> repositories;

    /**
     * 连接超时毫秒数
     */
    private final int connectTimeout;

    /**
     * 读取超时毫秒数
     */
    private final int readTimeout;

    /**
     * 下载阶段
     */
    private final String stage;

    public StarBotLibraryDownloader(List<String> repositories, int connectTimeout, int readTimeout, String stage) {
        this.repositories = List.copyOf(repositories);
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
        this.stage = stage;
    }

    /**
     * 并行下载并校验多个依赖文件
     * @param targets 依赖信息与文件保存路径映射
     * @return 下载失败的依赖与失败原因映射
     */
    public <T extends StarBotLibrary> Map<T, IOException> downloadAll(Map<T, Path> targets) throws IOException {
        if (targets.isEmpty()) {
            return Map.of();
        }

        // 为每个依赖创建下载任务
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(MAX_PARALLEL_DOWNLOADS, targets.size()));
        try (StarBotDownloadProgress progress = new StarBotDownloadProgress(stage, targets.size())) {
            List<T> libraries = new ArrayList<>(targets.keySet());
            List<Callable<IOException>> tasks = libraries.stream().<Callable<IOException>>map(library -> () -> {
                progress.start(library);
                try {
                    download(library, targets.get(library), progress);
                    return null;
                } catch (IOException e) {
                    return e;
                } finally {
                    progress.discard(library);
                }
            }).toList();

            // 等待任务完成并收集失败原因
            List<Future<IOException>> results = executor.invokeAll(tasks);
            Map<T, IOException> failures = new LinkedHashMap<>();
            for (int i = 0; i < results.size(); i++) {
                IOException failure = results.get(i).get();
                if (failure != null) {
                    failures.put(libraries.get(i), failure);
                }
            }
            return failures;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException(stage + "下载已中断");
        } catch (ExecutionException e) {
            throw new IOException(stage + "下载异常", e.getCause());
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 依次尝试各个 Maven 仓库，下载并校验成功后将依赖文件移到目标路径
     * @param library 待下载的依赖
     * @param target 依赖文件的保存路径
     * @param progress 下载进度
     */
    private void download(StarBotLibrary library, Path target, StarBotDownloadProgress progress) throws IOException {
        IOException failure = new IOException("无法下载依赖 " + library.getId() + ":" + library.getVersion());
        Files.createDirectories(target.getParent());
        for (String repository : repositories) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            Path part = Files.createTempFile(target.getParent(), target.getFileName() + ".", ".part");
            try {
                downloadToTempFile(repository, library, part, progress);
                if (!library.isUsable(part)) {
                    throw new IOException("依赖完整性校验失败");
                }
                try {
                    Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                }
                progress.complete(library);
                return;
            } catch (IOException | IllegalArgumentException e) {
                progress.failure(library, repository, e);
                failure.addSuppressed(e);
            } finally {
                Files.deleteIfExists(part);
            }
        }
        throw failure;
    }

    /**
     * 从 Maven 仓库下载依赖并分段写入临时文件
     * @param repository 仓库地址
     * @param library 待下载的依赖
     * @param part 下载用的临时文件路径
     * @param progress 下载进度
     */
    private void downloadToTempFile(String repository, StarBotLibrary library, Path part, StarBotDownloadProgress progress) throws IOException {
        // 建立仓库连接并设置超时
        URI uri = URI.create(repository.endsWith("/") ? repository : repository + "/").resolve(library.getRelativePath());
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
            throw new IOException("Maven 仓库地址协议必须为 HTTP 或 HTTPS");
        }

        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(connectTimeout);
        connection.setReadTimeout(readTimeout);
        connection.setRequestProperty("User-Agent", "StarBot");

        // 检查仓库响应并逐段写入文件
        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status);
            }

            long length = connection.getContentLengthLong();
            long expected = library instanceof StarBotLibrary.Locked locked ? locked.getSize() : length;
            long written = 0;
            progress.update(library, 0, expected);
            try (InputStream input = connection.getInputStream(); OutputStream file = Files.newOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException();
                    }

                    written += read;
                    if (expected >= 0 && written > expected) {
                        throw new IOException("文件长度大于预期");
                    }

                    file.write(buffer, 0, read);
                    progress.update(library, written, expected);
                }
            }

            // 检查写入长度是否与预期一致
            if (written < expected) {
                throw new IOException("文件长度小于预期，预期 " + expected + " 字节，实际 " + written + " 字节");
            }
        } finally {
            connection.disconnect();
        }
    }
}
