package com.starlwr.bot.core.bootstrap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * StarBot 核心依赖列表生成器
 */
public class StarBotRuntimeManifestGenerator {
    private StarBotRuntimeManifestGenerator() {
    }

    /**
     * 根据 Maven 仓库布局中的依赖生成 StarBot 核心依赖列表
     * @param args StarBot 核心依赖目录和依赖列表文件路径
     */
    public static void main(String[] args) throws IOException {
        Path repository = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Files.createDirectories(output.getParent());

        // 根据仓库路径记录依赖 Maven 坐标和校验信息
        Map<String, Path> jarsById = new HashMap<>();
        StringBuilder manifest = new StringBuilder();
        try (Stream<Path> files = Files.walk(repository)) {
            for (Path jar : files.filter(Files::isRegularFile).filter(path -> path.toString().endsWith(".jar")).sorted().toList()) {
                Path relative = repository.relativize(jar);
                int count = relative.getNameCount();
                if (count < 4) {
                    throw new IOException("无效的 StarBot 核心依赖路径：" + relative);
                }
                String group = relative.subpath(0, count - 3).toString().replace('\\', '.').replace('/', '.');
                String artifact = relative.getName(count - 3).toString();
                String version = relative.getName(count - 2).toString();
                StarBotLibrary library = new StarBotLibrary(group, artifact, version);
                String fileName = jar.getFileName().toString();
                String expectedFileName = library.getFileName();
                if (!fileName.equals(expectedFileName)) {
                    throw new IOException("StarBot 核心依赖文件名不正确：实际为 " + fileName + "，预期为 " + expectedFileName);
                }
                String id = library.getId();
                Path existing = jarsById.putIfAbsent(id, relative);
                if (existing != null) {
                    throw new IOException("检测到重复的 StarBot 核心依赖 " + id + "：" + existing.getFileName() + " 和 " + fileName);
                }
                manifest.append(group).append('\t')
                        .append(artifact).append('\t')
                        .append(version).append('\t')
                        .append(Files.size(jar)).append('\t')
                        .append(StarBotLibrary.sha256(jar)).append('\n');
            }
        }

        // 检查内容并写入文件
        if (jarsById.isEmpty()) {
            throw new IOException("StarBot 核心依赖列表为空");
        }
        Files.writeString(output, manifest, StandardCharsets.UTF_8);
    }
}
