package com.starlwr.bot.core.plugin;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * StarBot 插件加载器测试
 */
class StarBotPluginLoaderTest {
    @TempDir
    Path directory;

    /**
     * 验证同名构件的文件名匹配、缺少元数据时的回退和无法读取的依赖
     * @param matchingVersion 缺少元数据的 Jackson 2 文件名是否匹配声明版本
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void distinguishesDependenciesWithTheSameArtifactId(boolean matchingVersion) throws Exception {
        Path lib = Files.createDirectory(directory.resolve("lib"));
        writeJar(lib.resolve("jackson-databind-3.1.8.jar"), Map.of(
                "META-INF/maven/tools.jackson.core/jackson-databind/pom.properties",
                "groupId=tools.jackson.core\nartifactId=jackson-databind\nversion=3.1.8\n"));
        writeJar(lib.resolve(matchingVersion ? "jackson-databind-2.21.8.jar" : "jackson-databind-2.20.0.jar"), Map.of());
        writeJar(lib.resolve("legacy-1.0.jar"), Map.of());
        Files.writeString(lib.resolve("broken-1.0.jar"), "broken");
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        writeJar(plugins.resolve("model-provider.jar"), Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"model-provider","name":"Model Provider","version":"1.0"}
                        """,
                "dependency.json", """
                        {"dependencies":[
                            {"groupId":"tools.jackson.core","artifactId":"jackson-databind","version":"3.1.8"},
                            {"groupId":"com.fasterxml.jackson.core","artifactId":"jackson-databind","version":"2.21.8"},
                            {"groupId":"test","artifactId":"legacy","version":"2.0"},
                            {"groupId":"test","artifactId":"broken","version":"1.0"}
                        ],"plugins":[]}
                        """));

        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = ProcessHandle.current().info().command().orElseThrow();
        Path output = directory.resolve("dependencies.log");
        Process process = new ProcessBuilder(java, "-Dfile.encoding=UTF-8", "-cp", classpath, DependencyProbe.class.getName())
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
            List<String> expected = matchingVersion ? List.of("missing=test:broken")
                    : List.of("missing=com.fasterxml.jackson.core:jackson-databind", "missing=test:broken");
            assertThat(Files.readAllLines(output).stream().filter(line -> line.startsWith("missing=")))
                    .containsExactlyElementsOf(expected);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * 将指定条目写入测试 JAR
     * @param path JAR 路径
     * @param entries 条目名称与内容的映射
     */
    private static void writeJar(Path path, Map<String, String> entries) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
    }

    public static class DependencyProbe {
        /**
         * 加载当前目录的插件并输出尚未安装的依赖坐标
         * @param args 启动参数
         */
        public static void main(String[] args) {
            StarBotPluginLoader loader = new StarBotPluginLoader();
            loader.postProcessBeanDefinitionRegistry(new DefaultListableBeanFactory());
            loader.getNeedDownloadDependencies().values().stream().flatMap(List::stream)
                    .map(Dependency::getId).forEach(id -> System.out.println("missing=" + id));
        }
    }
}
