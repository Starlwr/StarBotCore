package com.starlwr.bot.core.plugin;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.config.action.SendTestMailAction;
import com.starlwr.bot.core.config.service.ConfigMetaRegistry;
import com.starlwr.bot.core.message.Message;
import com.starlwr.bot.core.message.PushTargetType;
import com.starlwr.bot.core.message.serializer.MessageSerializerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionOverrideException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationClassPostProcessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * StarBot 插件加载器测试
 */
class StarBotPluginLoaderTest {
    @TempDir
    Path directory;

    @Configuration(proxyBeanMethods = false)
    static class CoreConfiguration {
    }

    /**
     * 验证 Jackson 2 和 3 按 Maven 组区分并复用可确认的本地版本
     * @param localJackson2 是否已有 Jackson 2
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void distinguishesDependenciesWithTheSameArtifactId(boolean localJackson2) throws Exception {
        Path jackson3 = Files.createDirectories(directory.resolve("lib/tools/jackson/core/jackson-databind/3.1.8"))
                .resolve("jackson-databind-3.1.8.jar");
        Path jackson2 = Files.createDirectories(directory.resolve("plugins-lib/com/fasterxml/jackson/core/jackson-databind/2.20.0"))
                .resolve("jackson-databind-2.20.0.jar");
        writeJar(jackson3, Map.of("fixture.txt", "Jackson 3"));
        if (localJackson2) {
            writeJar(jackson2, Map.of("fixture.txt", "Jackson 2"));
        }
        Path sources = Files.createDirectories(directory.resolve("plugins-lib/com/fasterxml/jackson/core/jackson-databind/2.21.8"))
                .resolve("jackson-databind-2.21.8-sources.jar");
        writeJar(sources, Map.of("fixture.txt", "Jackson 2 sources"));
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        Path modelProvider = plugins.resolve("model-provider.jar");
        writeJar(modelProvider, Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"model-provider","name":"Model Provider","version":"1.0"}
                        """,
                "dependency.json", """
                        {"dependencies":[
                            {"groupId":"tools.jackson.core","artifactId":"jackson-databind","version":"3.1.8"},
                            {"groupId":"com.fasterxml.jackson.core","artifactId":"jackson-databind","version":"2.21.8"}
                        ],"plugins":[]}
                        """));
        writeJar(plugins.resolve("independent.jar"), Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"independent","name":"Independent","version":"1.0"}
                        """));
        writeJar(plugins.resolve("00-dependent.jar"), Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"dependent","name":"Dependent","version":"1.0"}
                        """,
                "dependency.json", """
                        {"plugins":[{"groupId":"test","artifactId":"model-provider","version":"1.0"}]}
                        """));
        String warning = "插件 model-provider.jar 依赖 com.fasterxml.jackson.core:jackson-databind:2.21.8，使用已有依赖版本 2.20.0";
        Logger logger = (Logger) LoggerFactory.getLogger(StarBotPluginPreparation.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            preparation.prepareLocalLibraries();
            assertThat(((URLClassLoader) preparation.getClassLoader()).getURLs()).anyMatch(url -> url.getPath().endsWith("independent.jar"));
            List<StarBotPlugin> prepared = preparation.getPreparedPlugins();
            assertThat(prepared).extracting(StarBotPlugin::getId).contains("test:independent");
            if (!localJackson2) {
                assertThat(prepared).extracting(StarBotPlugin::getId).doesNotContain("test:model-provider", "test:dependent");
                assertThat(preparation.getPluginFailures()).hasEntrySatisfying(modelProvider,
                        failure -> assertThat(failure.getReason()).isEqualTo("缺少 com.fasterxml.jackson.core:jackson-databind 依赖"));
                writeJar(jackson2, Map.of("fixture.txt", "Jackson 2"));
                preparation.prepareLocalLibraries();
            }
            assertThat(preparation.getPreparedPlugins()).extracting(StarBotPlugin::getId)
                    .containsSubsequence("test:model-provider", "test:dependent");
            assertThat(((URLClassLoader) preparation.getClassLoader()).getURLs()).contains(jackson2.toUri().toURL());
            assertThat(preparation.getPluginFailures()).doesNotContainKey(modelProvider);
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).contains(warning);

            // 再次准备依赖时，同一个版本冲突只提示一次
            preparation.prepareLocalLibraries();
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .filteredOn(warning::equals).containsExactly(warning);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * 选择最高的可用版本，版本相同时优先使用 lib 中的依赖
     * @param pluginLibraryVersion plugins-lib 中的依赖版本
     * @param pluginLibraryUsable plugins-lib 中的 JAR 是否可用
     * @param expectedDirectory 选中的依赖目录
     */
    @ParameterizedTest
    @CsvSource({"1.3,false,lib", "1.2,true,lib", "1.3,true,plugins-lib", "1.9,true,plugins-lib"})
    void selectsHighestUsableLocalDependency(String pluginLibraryVersion, boolean pluginLibraryUsable, String expectedDirectory) throws Exception {
        // 在两个目录中放置同一依赖的不同版本和损坏文件
        String artifactDirectory = "test/fixtures/sample-library/";
        Path libJar = Files.createDirectories(directory.resolve("lib/" + artifactDirectory + "1.2"))
                .resolve("sample-library-1.2.jar");
        writeJar(libJar, Map.of("fixture.txt", "lib"));
        Path damagedJar = Files.createDirectories(directory.resolve("lib/" + artifactDirectory + "1.9"))
                .resolve("sample-library-1.9.jar");
        Files.writeString(damagedJar, "damaged jar");
        Path pluginLibJar = Files.createDirectories(directory.resolve("plugins-lib/" + artifactDirectory + pluginLibraryVersion))
                .resolve("sample-library-" + pluginLibraryVersion + ".jar");
        if (pluginLibraryUsable) {
            writeJar(pluginLibJar, Map.of("fixture.txt", "plugins-lib"));
        } else {
            Files.writeString(pluginLibJar, "damaged jar");
        }

        // 根据插件声明的坐标查找依赖，并检查类路径选中的文件
        Path plugin = Files.createDirectory(directory.resolve("plugins")).resolve("uses-library.jar");
        writeJar(plugin, Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"uses-library","name":"Uses Library","version":"1.0"}
                        """,
                "dependency.json", """
                        {"dependencies":[{"groupId":"test.fixtures","artifactId":"sample-library","version":"2.0"}]}
                        """));
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            preparation.prepareLocalLibraries();
            Path expectedJar = "lib".equals(expectedDirectory) ? libJar : pluginLibJar;
            assertThat(preparation.hasMissingLibraries()).isFalse();
            assertThat(preparation.getPreparedPlugins()).extracting(StarBotPlugin::getId).containsExactly("test:uses-library");
            assertThat(((URLClassLoader) preparation.getClassLoader()).getURLs())
                    .containsExactly(plugin.toUri().toURL(), expectedJar.toUri().toURL());
        }
    }

    /**
     * 没有插件时，检查已有依赖后仍能通过类加载器访问 Core
     */
    @Test
    void preparesClassLoaderWithoutPlugins() throws Exception {
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            preparation.prepareLocalLibraries();
            ClassLoader classLoader = preparation.getClassLoader();
            assertThat(classLoader).isInstanceOf(URLClassLoader.class);
            assertThat(((URLClassLoader) classLoader).getURLs()).isEmpty();
            assertThat(classLoader.loadClass(SendTestMailAction.class.getName())).isSameAs(SendTestMailAction.class);
        }
    }

    /**
     * 验证不同扫描错误的日志级别、异常和配置中心诊断
     */
    @Test
    void reportsSpecificPluginScanFailures() throws Exception {
        // 准备缺少元数据、元数据无效、依赖声明错误和无法打开的插件
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        writeJar(plugins.resolve("missing.jar"), Map.of("fixture.txt", "Example"));
        writeJar(plugins.resolve("invalid.jar"), Map.of("plugin.json", "{"));
        writeJar(plugins.resolve("incomplete.jar"), Map.of("plugin.json", "{}"));
        writeJar(plugins.resolve("id.jar"), Map.of("plugin.json", """
                {"groupId":"test.","artifactId":"example"}
                """));
        writeJar(plugins.resolve("dependency.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"example"}
                """, "dependency.json", "{"));
        Files.writeString(plugins.resolve("broken.jar"), "broken");

        // 比较每个插件的错误日志和网页中的未加载原因
        Map<String, String> reasons = Map.of(
                "missing.jar", "缺少插件元数据 plugin.json",
                "invalid.jar", "插件元数据 plugin.json 中的 JSON 格式不正确",
                "incomplete.jar", "插件标识不完整",
                "id.jar", "插件标识格式不正确",
                "dependency.jar", "依赖处理失败",
                "broken.jar", "打开插件失败");
        Logger logger = (Logger) LoggerFactory.getLogger(StarBotPluginPreparation.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            ConfigMetaRegistry registry = new ConfigMetaRegistry(preparation.getPluginMetadata(), Map.of(), preparation.getPluginFailures());
            reasons.forEach((file, reason) -> {
                assertThat(appender.list).filteredOn(event -> event.getFormattedMessage().equals("无法加载插件 " + file + "：" + reason))
                        .singleElement().satisfies(event -> {
                            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                            assertThat(event.getThrowableProxy() != null).isEqualTo(List.of("id.jar", "dependency.jar", "broken.jar").contains(file));
                        });
                assertThat(registry.getDiagnostics()).anySatisfy(issue -> assertThat(issue)
                        .containsEntry("source", file).containsEntry("phase", "扫描").containsEntry("message", "插件未加载，" + reason));
            });
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * 验证准备加载插件和重建配置注册表时复用选中版本的元数据
     */
    @Test
    void readsMetadataFromTheSelectedPluginVersion() throws Exception {
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        for (String version : List.of("1.0", "2.0")) {
            writeJar(plugins.resolve("version-" + version + ".jar"), Map.of(
                    "plugin.json", """
                            {"groupId":"test","artifactId":"example","name":"Example","version":"%s"}
                            """.formatted(version),
                    "config/config.json", """
                            {"title":"Example %s","basePath":["starbot","example"],"groups":[
                              {"id":"settings","title":"Settings","fields":[{"key":"enabled","type":"boolean"}]}
                            ]}
                            """.formatted(version)));
        }
        for (String version : List.of("1.0", "2.0")) {
            writeJar(plugins.resolve("z-copy-" + version + ".jar"), Map.of("plugin.json", """
                    {"groupId":"test","artifactId":"example","name":"Example","version":"%s"}
                    """.formatted(version)));
        }
        Path invalidVersion = plugins.resolve("00-invalid.jar");
        writeJar(invalidVersion, Map.of("plugin.json", """
                {"groupId":"test","artifactId":"example","name":"Example","version":"0.5"}
                """, "dependency.json", "{", "config/config.json", """
                {"title":"旧配置","basePath":["starbot","example"],"groups":[]}
                """));
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            writeJar(plugins.resolve("late.jar"), Map.of("plugin.json", """
                    {"groupId":"test","artifactId":"late","name":"Late","version":"1.0"}
                    """));
            Path selectedJar = plugins.resolve("version-2.0.jar");
            List<PluginMetadataReadResult> results = preparation.getPluginMetadata();
            assertThat(preparation.getPreparedPlugins()).isEmpty();
            preparation.prepareLocalLibraries();
            assertThat(preparation.getDisabledConfigurations()).isEmpty();
            assertThat(results).singleElement().satisfies(result -> {
                assertThat(result.getFile()).isEqualTo(selectedJar);
                assertThat(preparation.getPreparedPlugins()).singleElement()
                        .satisfies(plugin -> assertThat(plugin.getMeta()).isSameAs(result.getPluginMeta()));
            });

            // 删除 JAR 后，两次构造均使用已校验的配置元数据
            Files.delete(selectedJar);
            ConfigMetaRegistry disabled = new ConfigMetaRegistry(results, Map.of(selectedJar, "缺少 test:library 依赖"), preparation.getPluginFailures());
            assertThat(disabled.getMeta()).filteredOn(module -> "test:example".equals(module.getString("id")))
                    .singleElement().satisfies(module -> {
                        assertThat(module.getString("disabledReason")).isEqualTo("缺少 test:library 依赖");
                        module.getJSONArray("groups").getJSONObject(0).put("title", "Edited");
                    });
            var disabledCore = disabled.getMeta().stream().filter(module -> "core".equals(module.getString("id"))).findFirst().orElseThrow();
            disabledCore.getJSONArray("groups").getJSONObject(0).put("title", "Edited");

            ConfigMetaRegistry metadata = new ConfigMetaRegistry(results, Map.of(), preparation.getPluginFailures());
            assertThat(metadata.getMeta()).filteredOn(module -> "test:example".equals(module.getString("id")))
                    .singleElement().satisfies(module -> {
                        assertThat(module.getString("title")).isEqualTo("Example 2.0");
                        assertThat(module).doesNotContainKey("disabledReason");
                        assertThat(module.getJSONArray("groups").getJSONObject(0).getString("title")).isEqualTo("Settings");
                    });
            assertThat(metadata.getMeta()).filteredOn(module -> "core".equals(module.getString("id")))
                    .singleElement().satisfies(module -> assertThat(module.getJSONArray("groups").getJSONObject(0).getString("title"))
                            .isNotEqualTo("Edited"));
            assertThat(metadata.getDiagnostics()).anySatisfy(issue -> {
                assertThat(issue.getString("source")).isEqualTo("00-invalid.jar");
                assertThat(issue.getString("phase")).isEqualTo("扫描");
            });
            assertThat(metadata.getDiagnostics()).anySatisfy(issue -> assertThat(issue)
                    .containsEntry("source", "version-1.0.jar")
                    .containsEntry("phase", "版本选择")
                    .containsEntry("message", "插件未加载，存在更高版本 2.0"));
            assertThat(metadata.getDiagnostics()).anySatisfy(issue -> assertThat(issue)
                    .containsEntry("source", "z-copy-1.0.jar").containsEntry("message", "插件未加载，存在更高版本 2.0"));
            assertThat(metadata.getDiagnostics()).anySatisfy(issue -> assertThat(issue)
                    .containsEntry("source", "z-copy-2.0.jar").containsEntry("message", "插件未加载，插件重复"));
        }
    }

    /**
     * 前置依赖不可用时保留插件配置页并停用配置
     * @param prerequisite 前置插件名称
     * @param reason 跳过原因
     */
    @ParameterizedTest
    @CsvSource({"missing,前置插件 test:missing 不可用", "dependent,插件间存在循环依赖"})
    void disablesConfigurationForUnavailablePluginDependencies(String prerequisite, String reason) throws Exception {
        // 准备前置插件不存在或依赖自身的插件
        Path plugin = Files.createDirectory(directory.resolve("plugins")).resolve("dependent.jar");
        writeJar(plugin, Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"dependent","name":"Dependent","version":"1.0"}
                        """,
                "dependency.json", """
                        {"plugins":[{"groupId":"test","artifactId":"%s","version":"1.0"}]}
                        """.formatted(prerequisite),
                "config/config.json", """
                        {"title":"前置插件测试","basePath":["starbot","dependent"],"groups":[
                          {"id":"settings","title":"配置","fields":[{"key":"enabled","type":"boolean"}]}
                        ]}
                        """));

        // 检查配置页仍然存在，并显示原有的停用原因和诊断
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            preparation.prepareLocalLibraries();
            assertThat(preparation.getPreparedPlugins()).isEmpty();
            assertThat(preparation.getDisabledConfigurations()).isEqualTo(Map.of(plugin, reason));
            ConfigMetaRegistry metadata = new ConfigMetaRegistry(preparation.getPluginMetadata(),
                    preparation.getDisabledConfigurations(), preparation.getPluginFailures());
            assertThat(metadata.getMeta()).filteredOn(module -> "test:dependent".equals(module.getString("id")))
                    .singleElement().satisfies(module -> assertThat(module.getString("disabledReason")).isEqualTo(reason));
            assertThat(metadata.getDiagnostics()).anySatisfy(issue -> assertThat(issue)
                    .containsEntry("source", "dependent.jar")
                    .containsEntry("phase", "排序")
                    .containsEntry("message", "插件未加载，" + reason));
        }
    }

    /**
     * 输出闭合的循环依赖链，并为依赖环中插件的配置页记录前置插件不可用
     */
    @Test
    void reportsPluginCyclesAndTheirUnavailableDependents() throws Exception {
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        Map<String, List<String>> dependencies = Map.of(
                "a", List.of("b", "c", "missing"), "b", List.of("a"),
                "c", List.of("d"), "d", List.of("a"),
                "self", List.of("self"), "dependent", List.of("a"), "extension", List.of("dependent"),
                "independent", List.of(), "00-independent-extension", List.of("independent"));
        for (Map.Entry<String, List<String>> entry : dependencies.entrySet()) {
            String id = entry.getKey();
            List<JSONObject> prerequisites = entry.getValue().stream()
                    .map(prerequisite -> JSONObject.of("groupId", "test", "artifactId", prerequisite, "version", "1.0"))
                    .toList();
            writeJar(plugins.resolve(id + ".jar"), Map.of(
                    "plugin.json", """
                            {"groupId":"test","artifactId":"%s","name":"%s","version":"1.0"}
                            """.formatted(id, id),
                    "dependency.json", JSONObject.of("plugins", prerequisites).toJSONString(),
                    "config/config.json", """
                            {"title":"%s","basePath":["starbot","%s"],"groups":[
                              {"id":"settings","title":"配置","fields":[{"key":"enabled","type":"boolean"}]}
                            ]}
                            """.formatted(id, id)));
        }

        // 检查链图、加载顺序和配置中心中的停用原因
        String reason = "插件间存在循环依赖";
        Map<Path, String> expected = Map.of(
                plugins.resolve("a.jar"), reason, plugins.resolve("b.jar"), reason,
                plugins.resolve("c.jar"), reason, plugins.resolve("d.jar"), reason,
                plugins.resolve("self.jar"), reason,
                plugins.resolve("dependent.jar"), "前置插件 test:a 不可用",
                plugins.resolve("extension.jar"), "前置插件 test:dependent 不可用");
        Logger logger = (Logger) LoggerFactory.getLogger(StarBotPluginPreparation.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            preparation.prepareLocalLibraries();
            assertThat(preparation.getPreparedPlugins()).extracting(StarBotPlugin::getId)
                    .containsExactly("test:independent", "test:00-independent-extension");
            assertThat(preparation.getDisabledConfigurations()).isEqualTo(expected);
            ConfigMetaRegistry registry = new ConfigMetaRegistry(preparation.getPluginMetadata(),
                    preparation.getDisabledConfigurations(), preparation.getPluginFailures());
            expected.forEach((file, failure) -> {
                String name = file.getFileName().toString();
                assertThat(registry.getMeta()).filteredOn(module -> name.equals(module.getString("sourceFile")))
                        .singleElement().satisfies(module -> assertThat(module.getString("disabledReason")).isEqualTo(failure));
                assertThat(registry.getDiagnostics()).anySatisfy(issue -> assertThat(issue)
                        .containsEntry("source", name)
                        .containsEntry("phase", "排序")
                        .containsEntry("message", "插件未加载，" + failure));
            });

            String heading = reason + "：";
            String separator = System.lineSeparator();
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .filteredOn(message -> message.startsWith(heading))
                    .containsExactly(
                            String.join(separator, heading, "┌─────┐", "| test:a", "↑     ↓", "| test:b", "└─────┘"),
                            String.join(separator, heading, "┌─────┐", "| test:c", "↑     ↓", "| test:d", "↑     ↓", "| test:a", "└─────┘"),
                            String.join(separator, heading, "┌──->──┐", "| test:self", "└──<-──┘"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * 验证插件加载准备尚未完成时中止 Bean 注册
     */
    @Test
    void requiresPreparedPlugins() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        StarBotPluginLoader loader = new StarBotPluginLoader();
        loader.setBeanFactory(beanFactory);

        assertThatThrownBy(() -> loader.postProcessBeanDefinitionRegistry(beanFactory))
                .isInstanceOf(IllegalStateException.class).hasMessage("StarBot 插件尚未准备完成");
    }

    /**
     * 验证插件组件的注册、Bean 替换和失败诊断
     * @param profileActive 替换组件所需的 Profile 是否启用
     * @param parseAllowed 解析条件是否满足
     * @param beanEnabled 是否启用插件配置类中的 Bean
     * @param registrationConflict 是否注册同名 Bean 以触发注册冲突
     */
    @ParameterizedTest
    @CsvSource({"false,true,true,false", "true,false,true,false", "true,true,false,false", "true,true,true,false", "true,true,true,true"})
    void usesApplicationEnvironmentForPluginComponentsAndBeans(boolean profileActive, boolean parseAllowed, boolean beanEnabled,
                                                               boolean registrationConflict) throws Exception {
        // 编译仅存在于插件中的组件
        String className = "test.plugin.PluginReplacement";
        Path source = Files.writeString(directory.resolve("PluginReplacement.java"), """
                package test.plugin;

                import com.starlwr.bot.core.plugin.RemoveBeanDefinition;
                import com.starlwr.bot.core.plugin.StarBotComponent;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.ConditionContext;
                import org.springframework.context.annotation.Conditional;
                import org.springframework.context.annotation.ConfigurationCondition;
                import org.springframework.context.annotation.Profile;
                import org.springframework.context.annotation.Scope;
                import org.springframework.core.type.AnnotatedTypeMetadata;

                @StarBotComponent
                @Profile("plugin-audit")
                @Conditional(PluginReplacement.ParseCondition.class)
                @RemoveBeanDefinition(name = "existingByExplicitName", type = PluginReplacement.class)
                @Scope("prototype")
                public class PluginReplacement {
                    @Bean
                    @ConditionalOnProperty(name = "plugin-audit.bean-enabled", havingValue = "true")
                    public PluginReplacement createPluginBean() {
                        return new PluginReplacement();
                    }

                    public static class ParseCondition implements ConfigurationCondition {
                        public ConfigurationPhase getConfigurationPhase() {
                            return ConfigurationPhase.PARSE_CONFIGURATION;
                        }

                        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
                            return context.getEnvironment().getProperty("plugin-audit.parse-allowed", Boolean.class, false);
                        }
                    }
                }

                @StarBotComponent
                @Profile("disabled-audit-component")
                class DisabledPluginComponent {
                }
                """);
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-proc:none", "-classpath", System.getProperty("java.class.path"), "-d", directory.toString(), source.toString())).isZero();
        String classPath = className.replace('.', '/');
        Map<String, Path> classes = new LinkedHashMap<>();
        for (String suffix : List.of(".class", "$ParseCondition.class")) {
            classes.put(classPath + suffix, directory.resolve(classPath + suffix));
        }
        String disabledPath = "test/plugin/DisabledPluginComponent.class";
        classes.put(disabledPath, directory.resolve(disabledPath));
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        writeJar(plugins.resolve("without-components.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"without-components"}
                """));
        Path invalidClass = Files.writeString(directory.resolve("Invalid.class"), "invalid class");
        writeJar(plugins.resolve("load-failure.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"load-failure"}
                """), Map.of("test/plugin/Invalid.class", invalidClass));
        writeJar(plugins.resolve("replacement.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"replacement","name":"Replacement","version":"1.0"}
                """), classes);

        // 登记仅保存类名或方法元数据的 Bean 定义
        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory)) {
            preparation.prepareLocalLibraries();
            DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
            beanFactory.setBeanClassLoader(preparation.getClassLoader());
            beanFactory.registerSingleton("starBotPluginPreparation", preparation);
            GenericBeanDefinition namedBean = new GenericBeanDefinition();
            namedBean.setBeanClassName(className);

            DefaultResourceLoader resourceLoader = new DefaultResourceLoader(preparation.getClassLoader());
            StandardEnvironment environment = new StandardEnvironment();
            environment.setActiveProfiles(profileActive ? "plugin-audit" : "other");
            environment.getPropertySources().addFirst(new MapPropertySource("pluginAudit",
                    Map.of("plugin-audit.bean-enabled", beanEnabled, "plugin-audit.parse-allowed", parseAllowed)));
            beanFactory.registerBeanDefinition("coreConfiguration", new AnnotatedGenericBeanDefinition(CoreConfiguration.class));
            ConfigurationClassPostProcessor processor = new ConfigurationClassPostProcessor();
            processor.setEnvironment(environment);
            processor.setResourceLoader(resourceLoader);
            beanFactory.registerSingleton(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME, processor);
            processor.postProcessBeanDefinitionRegistry(beanFactory);
            beanFactory.registerBeanDefinition("existingByName", namedBean);
            GenericBeanDefinition namedOnly = new GenericBeanDefinition();
            namedOnly.setBeanClass(String.class);
            beanFactory.registerBeanDefinition("existingByExplicitName", namedOnly);
            GenericBeanDefinition factoryBean = new GenericBeanDefinition();
            factoryBean.setSource(new SimpleMetadataReaderFactory(resourceLoader).getMetadataReader(className)
                    .getAnnotationMetadata().getAnnotatedMethods(Bean.class.getName()).iterator().next());
            beanFactory.registerBeanDefinition("existingFromFactory", factoryBean);

            StarBotPluginLoader loader = new StarBotPluginLoader();
            loader.setBeanFactory(beanFactory);
            loader.setEnvironment(environment);
            loader.setResourceLoader(resourceLoader);
            if (registrationConflict) {
                beanFactory.setAllowBeanDefinitionOverriding(false);
                beanFactory.registerBeanDefinition("pluginReplacement", namedOnly);
                assertThatThrownBy(() -> loader.postProcessBeanDefinitionRegistry(beanFactory))
                        .isInstanceOf(BeanDefinitionOverrideException.class).hasMessageContaining("pluginReplacement");
                assertThat(preparation.getPluginFailures()).doesNotContainKey(plugins.resolve("replacement.jar"));
                return;
            }

            loader.postProcessBeanDefinitionRegistry(beanFactory);
            assertThat(preparation.getPluginFailures())
                    .hasEntrySatisfying(plugins.resolve("load-failure.jar"), failure -> assertThat(failure.getReason()).isEqualTo("组件加载失败"))
                    .hasEntrySatisfying(plugins.resolve("without-components.jar"), failure -> assertThat(failure.getReason()).isEqualTo("无可注册的组件"));
            processor.postProcessBeanFactory(beanFactory);

            if (profileActive && parseAllowed) {
                Class<?> pluginClass = Class.forName(className, false, preparation.getClassLoader());
                assertThat(loader.getPlugins()).singleElement().satisfies(plugin -> {
                    assertThat(plugin.getId()).isEqualTo("test:replacement");
                    assertThat(plugin.getComponentClasses()).containsExactly(pluginClass);
                });
                assertThat(beanFactory.getBeanDefinitionNames())
                        .doesNotContain("existingByName", "existingByExplicitName", "existingFromFactory", "disabledPluginComponent")
                        .contains("pluginReplacement");
                assertThat(beanFactory.isPrototype("pluginReplacement")).isTrue();
                if (beanEnabled) {
                    assertThat(beanFactory.getBean("createPluginBean")).isInstanceOf(pluginClass);
                } else {
                    assertThat(beanFactory.containsBeanDefinition("createPluginBean")).isFalse();
                }
            } else {
                assertThat(loader.getPlugins()).isEmpty();
                assertThat(beanFactory.getBeanDefinitionNames()).contains("existingByName", "existingByExplicitName", "existingFromFactory")
                        .doesNotContain("pluginReplacement", "disabledPluginComponent", "createPluginBean");
                assertThat(preparation.getPluginFailures()).hasEntrySatisfying(plugins.resolve("replacement.jar"), failure -> {
                    assertThat(failure.getPhase()).isEqualTo("组件注册");
                    assertThat(failure.getReason()).isEqualTo("无满足注册条件的组件");
                });
            }
        }
    }

    /**
     * 验证插件消息元素序列器自动注册、消息段的往返转换和展示字符串
     */
    @Test
    void discoversPluginMessageElementSerializer() throws Exception {
        Path elementSource = Files.writeString(directory.resolve("Video.java"), """
                package test.plugin;

                import com.starlwr.bot.core.message.element.MessageElement;

                public record Video(String url) implements MessageElement {
                    @Override
                    public String getDisplay() { return "[视频]"; }
                }
                """);
        Path serializerSource = Files.writeString(directory.resolve("VideoSerializer.java"), """
                package test.plugin;

                import com.starlwr.bot.core.message.serializer.MessageElementSerializer;
                import com.starlwr.bot.core.plugin.StarBotComponent;
                import java.util.Map;

                @StarBotComponent
                public class VideoSerializer implements MessageElementSerializer<Video> {
                    public Class<Video> getType() { return Video.class; }
                    public String getTypeName() { return "video"; }
                    public Map<String, String> encode(Video element) { return Map.of("type", getTypeName(), "value", element.url()); }
                    public Video decode(Map<String, String> data) { return new Video(data.get("value")); }
                }
                """);
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-proc:none", "-encoding", "UTF-8", "-classpath", System.getProperty("java.class.path"), "-d", directory.toString(),
                elementSource.toString(), serializerSource.toString())).isZero();

        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        writeJar(plugins.resolve("video.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"video","name":"Video","version":"1.0"}
                """), Map.of(
                "test/plugin/Video.class", directory.resolve("test/plugin/Video.class"),
                "test/plugin/VideoSerializer.class", directory.resolve("test/plugin/VideoSerializer.class")
        ));

        try (StarBotPluginPreparation preparation = StarBotPluginPreparation.inspect(directory);
             var context = new AnnotationConfigApplicationContext()) {
            preparation.prepareLocalLibraries();
            context.setClassLoader(preparation.getClassLoader());
            context.getBeanFactory().registerSingleton("starBotPluginPreparation", preparation);
            context.register(StarBotPluginLoader.class);
            context.scan("com.starlwr.bot.core.message.serializer");
            context.refresh();

            var serializerService = context.getBean(MessageSerializerService.class);
            var segments = List.of(Map.of("type", "video", "value", "https://example.com/video.mp4"));
            var elements = serializerService.decode(segments);

            assertThat(context.getBean("videoSerializer").getClass().getClassLoader()).isSameAs(preparation.getClassLoader());
            assertThat(elements).singleElement().satisfies(element -> {
                assertThat(element.getClass().getName()).isEqualTo("test.plugin.Video");
                assertThat(element.getClass().getClassLoader()).isSameAs(preparation.getClassLoader());
            });
            assertThat(serializerService.encode(elements)).isEqualTo(segments);
            assertThat(Message.create("onebot", PushTargetType.GROUP, "1", List.of(elements)).get(0).getDisplay())
                    .isEqualTo("[视频]");
        }
    }

    /**
     * 将指定条目写入测试 JAR
     * @param path JAR 路径
     * @param entries 条目名称与内容的映射
     */
    private static void writeJar(Path path, Map<String, String> entries) throws IOException {
        writeJar(path, entries, Map.of());
    }

    /**
     * 将文本条目和类文件写入测试 JAR
     * @param path JAR 路径
     * @param entries 文本条目映射
     * @param classEntries 类文件映射
     */
    private static void writeJar(Path path, Map<String, String> entries, Map<String, Path> classEntries) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
            for (Map.Entry<String, Path> entry : classEntries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                Files.copy(entry.getValue(), jar);
                jar.closeEntry();
            }
        }
    }

}
