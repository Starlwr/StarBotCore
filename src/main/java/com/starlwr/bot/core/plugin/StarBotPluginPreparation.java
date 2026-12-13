package com.starlwr.bot.core.plugin;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.bootstrap.StarBotLibrary;
import com.starlwr.bot.core.bootstrap.StarBotLibraryDownloader;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.Strings;
import org.apache.maven.artifact.versioning.ComparableVersion;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * StarBot 插件加载准备
 */
@Slf4j
public class StarBotPluginPreparation implements AutoCloseable {
    /**
     * 版本比较器
     */
    private static final Comparator<String> VERSION_COMPARATOR = Comparator.comparing(ComparableVersion::new)
            .thenComparing(Comparator.naturalOrder());

    /**
     * 插件路径与失败状态映射
     */
    private final Map<Path, PluginFailure> failures = new LinkedHashMap<>();

    /**
     * 插件路径与读取结果映射
     */
    private final Map<Path, PluginMetadataReadResult> pluginMetadata = new LinkedHashMap<>();

    /**
     * 按前置依赖排序的插件列表
     */
    private final List<StarBotPlugin> orderedPlugins = new ArrayList<>();

    /**
     * 插件依赖准备结果
     */
    private LibraryPlan libraryPlan;

    /**
     * 已记录的依赖版本冲突键集合
     */
    private final Set<String> loggedVersionConflicts = new HashSet<>();

    /**
     * 可加载插件列表
     */
    @Getter
    private List<StarBotPlugin> preparedPlugins = List.of();

    /**
     * StarBot 运行目录
     */
    private final Path directory;

    /**
     * 插件类加载器
     */
    private URLClassLoader classLoader;

    /**
     * 插件依赖准备结果
     */
    @RequiredArgsConstructor
    private static class LibraryPlan {
        /**
         * Core 依赖映射
         */
        private final Map<String, StarBotLibrary> core;

        /**
         * 可用依赖与文件映射
         */
        private final Map<String, Map.Entry<StarBotLibrary, Path>> available;

        /**
         * 缺少的依赖与目标路径映射
         */
        private final Map<StarBotLibrary, Path> missing;
    }

    /**
     * 插件失败阶段
     */
    @RequiredArgsConstructor
    private enum FailureStage {
        DISCOVERY("扫描"),
        VERSION_SELECTION("版本选择"),
        ORDER("排序"),
        LIBRARIES("依赖准备"),
        COMPONENTS("组件注册");

        private final String description;
    }

    /**
     * 插件失败状态
     */
    public static class PluginFailure {
        /**
         * 失败阶段
         */
        private final FailureStage stage;

        /**
         * 失败原因
         */
        @Getter
        private final String reason;

        private PluginFailure(FailureStage stage, String reason) {
            this.stage = stage;
            this.reason = reason;
        }

        /**
         * 获取失败阶段名称
         * @return 阶段名称
         */
        public String getPhase() {
            return stage.description;
        }
    }

    private StarBotPluginPreparation(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    @Override
    public void close() throws IOException {
        URLClassLoader loader = classLoader;
        classLoader = null;
        if (loader != null) {
            loader.close();
        }
    }

    /**
     * 扫描已有插件，选择版本并按前置依赖排序
     * @param directory 运行目录
     * @return StarBot 插件加载准备
     */
    public static StarBotPluginPreparation inspect(Path directory) throws IOException {
        StarBotPluginPreparation preparation = new StarBotPluginPreparation(directory);
        List<StarBotPlugin> candidates = preparation.scanPluginJars();
        Map<String, StarBotPlugin> selected = preparation.selectPluginVersions(candidates);
        preparation.orderByPluginDependencies(selected);
        return preparation;
    }

    /**
     * 根据已有依赖确定可加载的插件，并记录需要下载的依赖
     */
    public void prepareLocalLibraries() throws IOException {
        // 为 Core 未提供的插件依赖选出最高声明版本
        Map<String, StarBotLibrary> core = coreLibraries();
        Path pluginLibraryDirectory = directory.resolve("plugins-lib");
        Map<String, StarBotLibrary> requested = new LinkedHashMap<>();
        for (StarBotPlugin plugin : orderedPlugins) {
            for (Dependency dependency : plugin.getDependencies()) {
                String id = dependency.getId();
                if (core.containsKey(id) || "com.starlwr:starbot-core".equals(id)) {
                    continue;
                }

                StarBotLibrary library = new StarBotLibrary(dependency.getGroupId(), dependency.getArtifactId(), dependency.getVersion());
                requested.merge(id, library, (first, second) -> VERSION_COMPARATOR.compare(first.getVersion(), second.getVersion()) >= 0 ? first : second);
            }
        }

        // 根据 Maven 坐标查找已有依赖文件
        Map<String, Map.Entry<StarBotLibrary, Path>> local = new HashMap<>();
        if (MapUtils.isNotEmpty(requested)) {
            collectLocal(directory.resolve("lib"), requested.values(), local);
            collectLocal(pluginLibraryDirectory, requested.values(), local);
        }

        // 记录缺少的依赖并确定可加载的插件
        Map<StarBotLibrary, Path> missing = new LinkedHashMap<>();
        requested.forEach((id, library) -> {
            if (!local.containsKey(id)) {
                missing.put(library, library.getLocalPath(pluginLibraryDirectory));
            }
        });

        LibraryPlan plan = new LibraryPlan(core, local, missing);
        assemblePlugins(plan);
        libraryPlan = plan;
    }

    /**
     * 判断是否还有需要下载的依赖
     * @return 是否还有需要下载的依赖
     */
    public boolean hasMissingLibraries() {
        return libraryPlan != null && MapUtils.isNotEmpty(libraryPlan.missing);
    }

    /**
     * 下载缺少的依赖，更新可加载的插件和类路径
     * @param repositories 仓库列表
     * @param connectTimeout 连接超时毫秒数
     * @param readTimeout 读取超时毫秒数
     */
    public void downloadAndReassemble(List<String> repositories, int connectTimeout, int readTimeout) throws IOException {
        // 下载缺少的依赖，将下载成功的文件加入可用依赖
        StarBotLibraryDownloader downloader = new StarBotLibraryDownloader(repositories, connectTimeout, readTimeout, "插件依赖");
        Map<StarBotLibrary, IOException> downloadFailures = downloader.downloadAll(libraryPlan.missing);
        Iterator<Map.Entry<StarBotLibrary, Path>> iterator = libraryPlan.missing.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<StarBotLibrary, Path> entry = iterator.next();
            StarBotLibrary library = entry.getKey();
            IOException failure = downloadFailures.get(library);
            if (failure != null) {
                log.error("下载插件依赖失败 {}:{}", library.getId(), library.getVersion(), failure);
                continue;
            }

            libraryPlan.available.put(library.getId(), Map.entry(library, entry.getValue()));
            iterator.remove();
        }

        // 根据下载结果更新可加载的插件和类路径
        assemblePlugins(libraryPlan);
    }

    /**
     * 获取已准备的插件类加载器
     * @return 类加载器
     */
    public ClassLoader getClassLoader() {
        return classLoader;
    }

    /**
     * 获取插件的元数据读取列表，插件的多个版本只会保留一个
     * @return 插件元数据读取结果列表
     */
    public List<PluginMetadataReadResult> getPluginMetadata() {
        return List.copyOf(pluginMetadata.values());
    }

    /**
     * 获取各阶段未能加载的插件及其原因
     * @return 插件路径与失败状态映射
     */
    public Map<Path, PluginFailure> getPluginFailures() {
        return Collections.unmodifiableMap(failures);
    }

    /**
     * 获取依赖不可用的插件及其配置停用原因
     * @return 插件路径与停用原因映射
     */
    public Map<Path, String> getDisabledConfigurations() {
        Map<Path, String> disabled = new LinkedHashMap<>();
        failures.forEach((file, failure) -> {
            if (failure.stage == FailureStage.LIBRARIES || failure.stage == FailureStage.ORDER) {
                disabled.put(file, failure.reason);
            }
        });
        return Map.copyOf(disabled);
    }

    /**
     * 输出因缺少依赖而跳过的插件
     */
    public void logLibraryFailures() {
        failures.forEach((file, failure) -> {
            if (failure.stage == FailureStage.LIBRARIES) {
                log.error("已跳过加载插件 {}：{}", file.getFileName(), failure.getReason());
            }
        });
    }

    /**
     * 记录未注册组件的插件及其原因
     * @param plugin 插件
     * @param reason 失败原因
     */
    public void recordRegistrationFailure(StarBotPlugin plugin, String reason) {
        recordFailure(plugin.getJarFile().toPath(), FailureStage.COMPONENTS, reason);
    }

    /**
     * 扫描插件目录并读取插件
     * @return 插件列表
     */
    private List<StarBotPlugin> scanPluginJars() throws IOException {
        Path path = directory.resolve("plugins");
        if (!Files.isDirectory(path)) {
            return List.of();
        }

        List<Path> pluginJars;
        try (Stream<Path> paths = Files.list(path)) {
            pluginJars = paths.filter(Files::isRegularFile).filter(file -> file.toString().endsWith(".jar")).sorted().toList();
        }
        return pluginJars.stream().map(this::readPluginJar).filter(Objects::nonNull).toList();
    }

    /**
     * 读取插件信息
     * @param file 插件路径
     * @return 插件信息，读取失败时返回 null
     */
    private StarBotPlugin readPluginJar(Path file) {
        try (JarFile jar = new JarFile(file.toFile())) {
            // 保存插件信息和配置元数据，供加载插件和显示配置页时使用
            PluginMetadataReadResult result = PluginMetadataReader.read(file, jar);
            pluginMetadata.put(file, result);
            if (result.getPluginMetaError() != null) {
                recordScanFailure(file, result.getPluginMetaError(), null);
                return null;
            }

            // 校验插件坐标
            StarBotPlugin plugin = new StarBotPlugin();
            plugin.setJarFile(file.toFile());
            StarBotPluginMeta meta = result.getPluginMeta();
            plugin.setMeta(meta);
            if (meta.getVersion() == null) {
                meta.setVersion("0");
            }
            try {
                StarBotLibrary.validateCoordinates(meta.getGroupId(), meta.getArtifactId(), meta.getVersion());
            } catch (IllegalArgumentException e) {
                recordScanFailure(file, "插件标识格式不正确", e);
                return null;
            }

            // 读取插件声明的依赖
            JarEntry entry = jar.getJarEntry("dependency.json");
            try (InputStream input = entry == null ? null : jar.getInputStream(entry)) {
                if (input != null) {
                    JSONObject info = JSON.parseObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
                    plugin.setDependencies(readDependencies(info, "dependencies"));
                    plugin.setPluginDependencies(readDependencies(info, "plugins"));
                }
            } catch (IOException | RuntimeException e) {
                recordScanFailure(file, "依赖处理失败", e);
                return null;
            }

            // 收录后续可检查的组件类名
            jar.stream().map(JarEntry::getName)
                    .filter(name -> name.endsWith(".class") && !name.startsWith("META-INF/"))
                    .filter(name -> !name.contains("$") && !name.endsWith("module-info.class") && !name.endsWith("package-info.class"))
                    .map(name -> Strings.CS.removeEnd(name, ".class").replace('/', '.'))
                    .forEach(plugin.getComponentClassNames()::add);

            return plugin;
        } catch (IOException | RuntimeException e) {
            pluginMetadata.computeIfAbsent(file, unreadableFile -> new PluginMetadataReadResult(unreadableFile, null, null, null,
                    JSONObject.of("severity", "error", "path", List.of(), "source", unreadableFile.getFileName().toString(),
                            "message", "插件打开失败，已跳过加载", "blocking", true)));
            recordScanFailure(file, "打开插件失败", e);
            return null;
        }
    }

    /**
     * 记录插件扫描失败的原因
     * @param file 插件路径
     * @param reason 失败原因
     * @param cause 引发失败的异常，无异常时为 null
     */
    private void recordScanFailure(Path file, String reason, Exception cause) {
        recordFailure(file, FailureStage.DISCOVERY, reason);
        log.error("无法加载插件 {}：{}", file.getFileName(), reason, cause);
    }

    /**
     * 为每个插件选择最高版本并筛选配置元数据
     * @param candidates 候选插件列表
     * @return 选中的插件映射
     */
    private Map<String, StarBotPlugin> selectPluginVersions(List<StarBotPlugin> candidates) {
        Map<String, StarBotPlugin> selected = new LinkedHashMap<>();
        for (StarBotPlugin candidate : candidates) {
            StarBotPlugin current = selected.get(candidate.getId());
            if (current == null) {
                selected.put(candidate.getId(), candidate);
            } else if (VERSION_COMPARATOR.compare(candidate.getMeta().getVersion(), current.getMeta().getVersion()) > 0) {
                skip(current, FailureStage.VERSION_SELECTION, "存在更高版本 " + candidate.getMeta().getVersion());
                selected.put(candidate.getId(), candidate);
            } else {
                String version = current.getMeta().getVersion();
                skip(candidate, FailureStage.VERSION_SELECTION, version.equals(candidate.getMeta().getVersion()) ? "插件重复" : "存在更高版本 " + version);
            }
        }

        // 根据选中的 JAR 排除同一插件的其他配置元数据
        pluginMetadata.values().removeIf(result -> {
            StarBotPluginMeta meta = result.getPluginMeta();
            StarBotPlugin plugin = meta == null ? null : selected.get(meta.getId());
            return plugin != null && !plugin.getJarFile().toPath().equals(result.getFile());
        });

        return selected;
    }

    /**
     * 对插件进行拓扑排序，跳过前置插件不可用或存在循环依赖的插件
     * @param selected 待排序插件
     */
    private void orderByPluginDependencies(Map<String, StarBotPlugin> selected) {
        skipPluginsInCycles(selected);
        Set<String> ready = new HashSet<>();
        while (MapUtils.isNotEmpty(selected)) {
            Iterator<StarBotPlugin> iterator = selected.values().iterator();
            while (iterator.hasNext()) {
                StarBotPlugin plugin = iterator.next();
                if (plugin.getPluginDependencies().stream().allMatch(dependency -> ready.contains(dependency.getId()))) {
                    orderedPlugins.add(plugin);
                    ready.add(plugin.getId());
                    iterator.remove();
                    continue;
                }

                Optional<Dependency> unavailable = plugin.getPluginDependencies().stream()
                        .filter(dependency -> !ready.contains(dependency.getId()) && !selected.containsKey(dependency.getId()))
                        .findFirst();
                if (unavailable.isPresent()) {
                    skip(plugin, FailureStage.ORDER, "前置插件 " + unavailable.get().getId() + " 不可用");
                    iterator.remove();
                }
            }
        }
    }

    /**
     * 输出并跳过存在循环依赖的插件
     * @param selected 待排序插件
     */
    private void skipPluginsInCycles(Map<String, StarBotPlugin> selected) {
        String reason = "插件间存在循环依赖";
        Set<String> cyclicPlugins = new LinkedHashSet<>();
        for (String id : selected.keySet()) {
            if (cyclicPlugins.contains(id)) {
                continue;
            }
            List<String> cycle = findPluginCycle(id, selected);
            if (CollectionUtils.isNotEmpty(cycle)) {
                cyclicPlugins.addAll(cycle);
                log.error("{}：{}{}", reason, System.lineSeparator(), formatPluginCycle(cycle));
            }
        }
        for (String id : cyclicPlugins) {
            StarBotPlugin plugin = selected.remove(id);
            log.error("已跳过加载插件 {}：{}", plugin.getJarFile().getName(), reason);
            recordFailure(plugin.getJarFile().toPath(), FailureStage.ORDER, reason);
        }
    }

    /**
     * 查找存在循环依赖的插件列表
     * @param id 插件标识
     * @param selected 待排序插件
     * @return 循环中的插件标识列表，无循环时为空
     */
    private List<String> findPluginCycle(String id, Map<String, StarBotPlugin> selected) {
        Deque<String> pending = new ArrayDeque<>();
        Map<String, String> previous = new HashMap<>();
        pending.addLast(id);
        previous.put(id, id);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            for (Dependency dependency : selected.get(current).getPluginDependencies()) {
                String dependencyId = dependency.getId();
                if (id.equals(dependencyId)) {
                    Deque<String> cycle = new ArrayDeque<>();
                    for (String member = current; !id.equals(member); member = previous.get(member)) {
                        cycle.addFirst(member);
                    }
                    cycle.addFirst(id);
                    return List.copyOf(cycle);
                }
                if (selected.containsKey(dependencyId) && previous.putIfAbsent(dependencyId, current) == null) {
                    pending.addLast(dependencyId);
                }
            }
        }
        return List.of();
    }

    /**
     * 获取循环依赖链图
     * @param cycle 存在循环依赖的插件标识列表
     * @return 循环依赖链图
     */
    private String formatPluginCycle(List<String> cycle) {
        String lineSeparator = System.lineSeparator();
        boolean selfCycle = cycle.size() == 1;
        String top = selfCycle ? "┌──->──┐" : "┌─────┐";
        String bottom = selfCycle ? "└──<-──┘" : "└─────┘";
        return top + lineSeparator + "| " + String.join(lineSeparator + "↑     ↓" + lineSeparator + "| ", cycle)
                + lineSeparator + bottom;
    }

    /**
     * 获取 StarBot 核心依赖和核心版本
     * @return 核心依赖映射
     */
    private Map<String, StarBotLibrary> coreLibraries() throws IOException {
        Map<String, StarBotLibrary> libraries = new LinkedHashMap<>();
        for (StarBotLibrary library : StarBotLibrary.readCoreLibraries()) {
            libraries.put(library.getId(), library);
        }

        // 从构建信息读取 StarBot Core 版本
        try (InputStream input = getClass().getResourceAsStream("/META-INF/build-info.properties")) {
            if (input != null) {
                Properties build = new Properties();
                build.load(input);
                String version = build.getProperty("build.version");
                if (version != null) {
                    StarBotLibrary library = new StarBotLibrary("com.starlwr", "starbot-core", version);
                    libraries.put(library.getId(), library);
                }
            }
        }
        return libraries;
    }

    /**
     * 根据 Maven 坐标查找所需依赖的最高可用版本
     * @param root 依赖目录
     * @param requested 需查找的依赖集合
     * @param local 已有依赖映射
     */
    private void collectLocal(Path root, Collection<StarBotLibrary> requested, Map<String, Map.Entry<StarBotLibrary, Path>> local) throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        for (StarBotLibrary dependency : requested) {
            Path artifactDirectory = dependency.getLocalArtifactDirectory(root);
            if (!isLocalLibraryDirectory(root, artifactDirectory)) {
                continue;
            }

            // 检查各版本对应的 JAR，版本相同时保留先找到的文件
            try (Stream<Path> directories = Files.list(artifactDirectory)) {
                for (Path versionDirectory : directories.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                    StarBotLibrary library;
                    try {
                        library = new StarBotLibrary(dependency.getGroupId(), dependency.getArtifactId(),
                                versionDirectory.getFileName().toString());
                    } catch (IllegalArgumentException e) {
                        continue;
                    }

                    Path file = versionDirectory.resolve(library.getFileName());
                    if (library.isUsable(file)) {
                        local.merge(library.getId(), Map.entry(library, file), (first, second) -> VERSION_COMPARATOR
                                .compare(first.getKey().getVersion(), second.getKey().getVersion()) >= 0 ? first : second);
                    }
                }
            }
        }
    }

    /**
     * 检查依赖目录是否存在且路径中没有符号链接
     * @param root 依赖存放目录
     * @param directory 存放该依赖各版本的目录
     * @return 依赖目录是否存在且路径中没有符号链接
     */
    private boolean isLocalLibraryDirectory(Path root, Path directory) {
        Path current = root;
        for (Path segment : root.relativize(directory)) {
            current = current.resolve(segment);
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 根据插件依赖准备结果设置可用插件和类路径
     * @param plan 插件依赖准备结果
     */
    private void assemblePlugins(LibraryPlan plan) throws IOException {
        Set<String> failed = new HashSet<>();
        plan.missing.keySet().forEach(library -> failed.add(library.getId()));

        // 跳过依赖不可用的插件并收录其余插件的类路径
        Set<String> ready = new HashSet<>();
        List<URL> urls = new ArrayList<>();
        Set<Path> selectedPaths = new LinkedHashSet<>();
        List<StarBotPlugin> prepared = new ArrayList<>();
        failures.values().removeIf(failure -> failure.stage == FailureStage.LIBRARIES || failure.stage == FailureStage.COMPONENTS);
        for (StarBotPlugin plugin : orderedPlugins) {
            String reason = unavailableReason(plugin, failed, ready);
            if (reason != null) {
                recordFailure(plugin.getJarFile().toPath(), FailureStage.LIBRARIES, reason);
                continue;
            }
            for (Dependency dependency : plugin.getDependencies()) {
                String id = dependency.getId();
                StarBotLibrary selected = plan.core.get(id);
                if (selected == null && plan.available.containsKey(id)) {
                    Map.Entry<StarBotLibrary, Path> entry = plan.available.get(id);
                    selected = entry.getKey();
                    selectedPaths.add(entry.getValue());
                }
                if (selected != null && !dependency.getVersion().equals(selected.getVersion())
                        && loggedVersionConflicts.add(String.join("|", plugin.getId(), id,
                                dependency.getVersion(), selected.getVersion()))) {
                    log.warn("插件 {} 依赖 {}:{}，使用已有依赖版本 {}", plugin.getJarFile().getName(), id,
                            dependency.getVersion(), selected.getVersion());
                }
            }
            ready.add(plugin.getId());
            prepared.add(plugin);
            urls.add(plugin.getJarFile().toURI().toURL());
        }

        // 将插件路径和所选依赖加入同一个类加载器
        for (Path path : selectedPaths) {
            urls.add(path.toUri().toURL());
        }
        updatePluginClassLoader(urls);
        preparedPlugins = List.copyOf(prepared);
    }

    /**
     * 获取插件首个不可用的依赖
     * @param plugin 插件
     * @param failed 下载失败或缺失的依赖
     * @param ready 已准备的插件
     * @return 跳过原因
     */
    private String unavailableReason(StarBotPlugin plugin, Set<String> failed, Set<String> ready) {
        for (Dependency dependency : plugin.getPluginDependencies()) {
            if (!ready.contains(dependency.getId())) {
                return "前置插件 " + dependency.getId() + " 不可用";
            }
        }
        for (Dependency dependency : plugin.getDependencies()) {
            if (failed.contains(dependency.getId())) {
                return "缺少 " + dependency.getId() + " 依赖";
            }
        }

        return null;
    }

    /**
     * 插件类路径变化时替换类加载器并关闭旧加载器
     * @param urls 类路径列表
     */
    private void updatePluginClassLoader(List<URL> urls) {
        if (classLoader != null && urls.equals(Arrays.asList(classLoader.getURLs()))) {
            return;
        }

        URLClassLoader previous = classLoader;
        classLoader = new URLClassLoader("StarBot Plugins", urls.toArray(URL[]::new), getClass().getClassLoader());
        if (previous != null) {
            try {
                previous.close();
            } catch (IOException e) {
                log.warn("关闭预检插件类加载器失败", e);
            }
        }
    }

    /**
     * 将插件标记为跳过
     * @param plugin 插件
     * @param stage 跳过阶段
     * @param reason 跳过原因
     */
    private void skip(StarBotPlugin plugin, FailureStage stage, String reason) {
        log.error("已跳过加载插件 {}：{}", plugin.getJarFile().getName(), reason);
        recordFailure(plugin.getJarFile().toPath(), stage, reason);
    }

    /**
     * 记录插件未能加载的阶段和原因
     * @param file 插件路径
     * @param stage 失败阶段
     * @param reason 失败原因
     */
    private void recordFailure(Path file, FailureStage stage, String reason) {
        failures.put(file, new PluginFailure(stage, reason));
    }

    /**
     * 读取依赖声明并校验
     * @param info 依赖声明
     * @param key 依赖声明字段名
     * @return 依赖列表
     */
    private List<Dependency> readDependencies(JSONObject info, String key) {
        List<Dependency> dependencies = info.getList(key, Dependency.class);
        if (dependencies == null) {
            return List.of();
        }

        dependencies.forEach(dependency -> StarBotLibrary.validateCoordinates(dependency.getGroupId(), dependency.getArtifactId(), dependency.getVersion()));
        return dependencies;
    }
}
