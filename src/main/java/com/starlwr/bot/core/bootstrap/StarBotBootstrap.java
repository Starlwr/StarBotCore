package com.starlwr.bot.core.bootstrap;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * StarBot 启动入口
 */
public class StarBotBootstrap {
    private StarBotBootstrap() {
    }

    /**
     * 准备依赖库并启动 StarBot
     * @param args 启动参数
     */
    public static void main(String[] args) throws Throwable {
        // 输出 StarBot Banner 并准备依赖库路径
        StarBotBanner.print(args);
        try {
            System.setProperty("loader.path", prepareLibraries());
            System.setProperty("loader.home", ".");
        } catch (IOException | IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }

        // 在当前进程中启动 Spring Boot
        Class<?> launcher = Class.forName("org.springframework.boot.loader.launch.PropertiesLauncher");
        try {
            launcher.getMethod("main", String[].class).invoke(null, (Object) args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * 根据依赖库清单准备并返回依赖库类路径
     * @return 依赖库路径
     */
    private static String prepareLibraries() throws IOException {
        // 读取依赖库清单
        List<StarBotLibrary.Locked> libraries = StarBotLibrary.readCoreLibraries();
        if (libraries.isEmpty()) {
            throw new IOException("StarBot 核心依赖列表为空，请检查启动包完整性");
        }

        // 检查引导入口自带的依赖库和已下载的依赖库
        Path directory = Path.of("lib").toAbsolutePath().normalize();
        Map<StarBotLibrary.Locked, Path> selected = new LinkedHashMap<>();
        Map<StarBotLibrary.Locked, Path> missing = new LinkedHashMap<>();
        for (StarBotLibrary.Locked library : libraries) {
            String metadata = "/META-INF/maven/" + library.getId().replace(':', '/') + "/pom.properties";
            if (StarBotBootstrap.class.getResource(metadata) != null) {
                continue;
            }

            Path target = library.getLocalPath(directory);
            selected.put(library, target);
            if (!library.isUsable(target)) {
                missing.put(library, target);
            }
        }

        // 从 Maven 仓库补齐缺少的运行库
        StarBotLibraryDownloader downloader = new StarBotLibraryDownloader(
                StarBotLibraryDownloader.DEFAULT_REPOSITORIES, 10000, 30000, "StarBot 核心依赖");
        Map<StarBotLibrary.Locked, IOException> failures = downloader.downloadAll(missing);
        if (!failures.isEmpty()) {
            String coordinates = failures.keySet().stream()
                    .map(library -> library.getId() + ":" + library.getVersion())
                    .collect(Collectors.joining("，"));
            throw new IOException("缺少 StarBot 核心依赖：" + coordinates);
        }

        // 生成相对于运行目录的依赖库类路径列表
        return selected.values().stream()
                .map(directory.getParent()::relativize)
                .map(path -> path.toString().replace('\\', '/'))
                .collect(Collectors.joining(","));
    }
}
