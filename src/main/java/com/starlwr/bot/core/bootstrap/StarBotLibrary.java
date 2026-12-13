package com.starlwr.bot.core.bootstrap;

import lombok.Getter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * StarBot 依赖信息
 */
public class StarBotLibrary {
    /**
     * Core 依赖信息文件路径
     */
    private static final String MANIFEST = "/META-INF/starbot-runtime-libraries.tsv";

    /**
     * Maven 标识校验规则
     */
    private static final Pattern MAVEN_ID_PATTERN = Pattern.compile("[A-Za-z0-9_.-]+");

    /**
     * 依赖版本校验规则
     */
    private static final Pattern VERSION_PATTERN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.+~-]*");

    /**
     * Core 依赖列表
     */
    private static List<Locked> manifest;

    /**
     * 依赖组名
     */
    @Getter
    private final String groupId;

    /**
     * 依赖名称
     */
    @Getter
    private final String artifactId;

    /**
     * 依赖版本
     */
    @Getter
    private final String version;

    /**
     * 带校验信息的依赖
     */
    public static final class Locked extends StarBotLibrary {
        /**
         * 预期的文件字节数
         */
        @Getter
        private final long size;

        /**
         * 预期的文件 SHA-256
         */
        @Getter
        private final String sha256;

        public Locked(String groupId, String artifactId, String version, long size, String sha256) {
            super(groupId, artifactId, version, "无效的 StarBot 核心依赖版本信息：");
            if (size <= 0 || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("无效的 StarBot 核心依赖校验信息，请检查启动包完整性");
            }
            this.size = size;
            this.sha256 = sha256;
        }

        /**
         * 检查文件大小和 SHA-256 是否与预期值一致
         * @param path 文件路径
         * @return 文件是否可用
         */
        @Override
        public boolean isUsable(Path path) {
            if (!Files.isRegularFile(path)) {
                return false;
            }
            try {
                return Files.size(path) == size && StarBotLibrary.sha256(path).equals(sha256);
            } catch (IOException e) {
                return false;
            }
        }
    }

    public StarBotLibrary(String groupId, String artifactId, String version) {
        this(groupId, artifactId, version, "无效的依赖字段 version：");
    }

    private StarBotLibrary(String groupId, String artifactId, String version, String versionError) {
        validateCoordinates(groupId, artifactId, version, versionError);
        this.groupId = groupId;
        this.artifactId = artifactId;
        this.version = version;
    }

    /**
     * 校验 Maven 坐标
     * @param groupId 依赖组名
     * @param artifactId 依赖名称
     * @param version 依赖版本
     */
    public static void validateCoordinates(String groupId, String artifactId, String version) {
        validateCoordinates(groupId, artifactId, version, "无效的依赖字段 version：");
    }

    /**
     * 读取 Core 依赖信息
     * @return Core 依赖列表
     */
    public static synchronized List<Locked> readCoreLibraries() throws IOException {
        if (manifest != null) {
            return manifest;
        }

        InputStream input = StarBotLibrary.class.getResourceAsStream(MANIFEST);
        if (input == null) {
            manifest = List.of();
            return manifest;
        }

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            List<Locked> libraries = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split("\t", -1);
                if (fields.length != 5) {
                    throw new IOException("StarBot 核心依赖列表格式错误，请检查启动包完整性");
                }
                try {
                    libraries.add(new Locked(fields[0], fields[1], fields[2], Long.parseLong(fields[3]), fields[4]));
                } catch (NumberFormatException e) {
                    throw new IOException("StarBot 核心依赖列表格式错误，请检查启动包完整性", e);
                }
            }
            manifest = List.copyOf(libraries);
            return manifest;
        }
    }

    /**
     * 获取依赖唯一标识
     * @return 依赖唯一标识
     */
    public String getId() {
        return groupId + ":" + artifactId;
    }

    /**
     * 获取 JAR 文件名
     * @return JAR 文件名
     */
    public String getFileName() {
        return artifactId + "-" + version + ".jar";
    }

    /**
     * 获取依赖相对路径
     * @return 依赖相对路径
     */
    public String getRelativePath() {
        return getArtifactRelativePath() + "/" + version + "/" + getFileName();
    }

    /**
     * 根据依赖目录获取本地 JAR 文件路径
     * @param directory 依赖存放目录
     * @return 本地 JAR 文件路径
     */
    public Path getLocalPath(Path directory) {
        return directory.resolve(getRelativePath());
    }

    /**
     * 获取存放当前依赖各版本的目录路径
     * @param directory 依赖存放目录
     * @return 存放当前依赖各版本的目录路径
     */
    public Path getLocalArtifactDirectory(Path directory) {
        return directory.resolve(getArtifactRelativePath());
    }

    /**
     * 检查 JAR 是否可用
     * @param path JAR 文件路径
     * @return JAR 是否可用
     */
    public boolean isUsable(Path path) {
        if (!Files.isRegularFile(path)) {
            return false;
        }

        try (JarFile jar = new JarFile(path.toFile())) {
            return jar.size() > 0;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 计算文件的 SHA-256
     * @param path 待校验文件路径
     * @return 十六进制摘要
     */
    public static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 获取存放依赖各版本的相对目录
     * @return 根据组名和依赖名称拼接的目录
     */
    private String getArtifactRelativePath() {
        return groupId.replace('.', '/') + "/" + artifactId;
    }

    /**
     * 校验 Maven 坐标
     * @param groupId 依赖组名
     * @param artifactId 依赖名称
     * @param version 依赖版本
     * @param versionError 版本错误提示
     */
    private static void validateCoordinates(String groupId, String artifactId, String version, String versionError) {
        validate(groupId, MAVEN_ID_PATTERN, "无效的依赖字段 groupId：");
        if (groupId.startsWith(".") || groupId.contains("..")) {
            throw new IllegalArgumentException("无效的依赖字段 groupId，组名包含空段：" + groupId);
        }
        validate(artifactId, MAVEN_ID_PATTERN, "无效的依赖字段 artifactId：");
        validate(version, VERSION_PATTERN, versionError);
    }

    /**
     * 检查依赖字段是否合法
     * @param value 字段值
     * @param pattern 字段校验规则
     * @param message 错误提示
     */
    private static void validate(String value, Pattern pattern, String message) {
        if (!pattern.matcher(Objects.requireNonNull(value)).matches() || value.endsWith(".")) {
            throw new IllegalArgumentException(message + value);
        }
    }
}
