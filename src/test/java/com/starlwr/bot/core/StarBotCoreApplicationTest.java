package com.starlwr.bot.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.config.ConfigService;
import com.starlwr.bot.core.config.SpringPropertyBridge;
import com.starlwr.bot.core.config.StarBotConfiguration;
import com.starlwr.bot.core.config.security.ConfigPasswordUtil;
import com.starlwr.bot.core.config.service.ConfigMetaRegistry;
import com.starlwr.bot.core.config.web.ConfigWebEndpoint;
import com.starlwr.bot.core.config.web.StandaloneConfigCenter;
import com.sun.net.httpserver.HttpServer;
import lombok.Getter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.LogLevel;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import javax.tools.ToolProvider;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * StarBotCore 启动类测试
 */
class StarBotCoreApplicationTest {
    @TempDir
    Path directory;

    /**
     * 配置元数据注册表
     */
    private ConfigMetaRegistry registry;

    /**
     * Spring 属性桥接器
     */
    private SpringPropertyBridge springPropertyBridge;

    /**
     * 插件启动测试配置类
     */
    @Getter
    @StarBotConfiguration(prefix = "starbot.audit-defaults")
    public static class PluginDefaults {
        /**
         * 测试值
         */
        private final String value = "ready";
    }

    @BeforeEach
    void setUp() throws IOException {
        registry = new ConfigMetaRegistry(List.of(), Map.of(), Map.of());
        springPropertyBridge = new SpringPropertyBridge(registry);
    }

    /**
     * 未设置固定密码时生成不同的字母数字密码，且不写入配置文件
     */
    @Test
    void generatesFreshAlphanumericPasswordsWithoutSavingThem() {
        Path path = directory.resolve("config.json");
        ConfigService config = new ConfigService(path, registry, springPropertyBridge, false);
        ConfigWebEndpoint firstEndpoint = ConfigWebEndpoint.create(config, null, getClass().getClassLoader());
        ConfigWebEndpoint secondEndpoint = ConfigWebEndpoint.create(config, null, getClass().getClassLoader());
        try {
            String first = (String) ReflectionTestUtils.getField(firstEndpoint, "randomPassword");
            String second = (String) ReflectionTestUtils.getField(secondEndpoint, "randomPassword");
            assertThat(first).matches("[A-Za-z0-9]{32}").isNotEqualTo(second);
            assertThat(second).matches("[A-Za-z0-9]{32}");
            assertThat(path).doesNotExist();
        } finally {
            firstEndpoint.destroy();
            secondEndpoint.destroy();
            config.destroy();
        }
    }

    /**
     * 配置中心就绪前读取已设置的密码摘要，不输出弱密码警告
     */
    @Test
    void readsCustomPasswordWithoutWarningBeforeConfigCenterIsReady() throws Exception {
        Path path = directory.resolve("config.json");
        String encoded = ConfigPasswordUtil.encode("12345678");
        Files.writeString(path, "{\"starbot\":{\"core\":{\"config-center\":{\"password\":\"" + encoded + "\"}}}}");
        ConfigService config = new ConfigService(path, registry, springPropertyBridge, false);
        Logger logger = (Logger) LoggerFactory.getLogger(ConfigWebEndpoint.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ConfigWebEndpoint endpoint = ConfigWebEndpoint.create(config, null, getClass().getClassLoader());
            try {
                assertThat(endpoint).extracting("passwordHash").isEqualTo(encoded);
                assertThat(appender.list).isEmpty();
            } finally {
                endpoint.destroy();
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            config.destroy();
        }
    }

    /**
     * 点号和方括号写法均将完整包名绑定为日志级别 Map 的键
     */
    @Test
    void bindsPackageLogLevelsWithDotsAndBrackets() {
        for (String key : List.of("logging.level.com.example", "logging.level[com.example]")) {
            StandardEnvironment environment = new StandardEnvironment();
            environment.getPropertySources().addFirst(new MapPropertySource("configJson", Map.of(key, "DEBUG")));
            Map<String, LogLevel> levels = Binder.get(environment).bind("logging.level", Bindable.mapOf(String.class, LogLevel.class))
                    .orElseThrow(IllegalStateException::new);
            assertThat(levels).containsExactlyEntriesOf(Map.of("com.example", LogLevel.DEBUG));
        }
    }

    /**
     * 桥接嵌套高级配置时保留包名和类名中的点号及大小写
     */
    @Test
    void preservesLiteralMapKeysWhenBridgingAdvancedLoggingConfiguration() throws Exception {
        Path file = directory.resolve("config.json");
        Files.writeString(file, """
                {"advanced":{"logging.level":{"com.example":"DEBUG","com.example.DemoService":"TRACE"}}}
                """);
        ConfigService config = new ConfigService(file, registry, springPropertyBridge, false);
        Map<String, Object> properties;
        try {
            properties = config.getSpringProperties();
        } finally {
            config.destroy();
        }
        assertThat(properties).containsEntry("logging.level[com.example]", "DEBUG")
                .containsEntry("logging.level[com.example.DemoService]", "TRACE");
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("configJson", properties));
        Map<String, LogLevel> levels = Binder.get(environment).bind("logging.level", Bindable.mapOf(String.class, LogLevel.class))
                .orElseThrow(IllegalStateException::new);
        assertThat(levels).containsExactlyInAnyOrderEntriesOf(Map.of("com.example", LogLevel.DEBUG,
                "com.example.DemoService", LogLevel.TRACE));
    }

    /**
     * 独立配置中心的监听端口无效时使用默认端口
     * @param value 无效端口
     */
    @ParameterizedTest
    @ValueSource(strings = {"invalid", "65536", "7827.5", "${missing.port}"})
    void fallsBackToDefaultConfigurationPort(String value) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("invalidPort", Map.of("server.port", value)));
        Integer port = ReflectionTestUtils.invokeMethod(StandaloneConfigCenter.class, "configurationPort", environment, false);
        assertThat(port).isEqualTo(7827);
        assertThat(environment.getProperty("server.port", Integer.class)).isEqualTo(7827);
    }

    /**
     * 独立配置中心启动属性转换失败时不输出配置值
     */
    @Test
    void reportsInvalidStartupConfigurationWithoutLoggingValues() throws Exception {
        Path data = Files.createDirectories(directory.resolve("data"));
        Files.writeString(data.resolve("config.json"), "{\"advanced\":{\"starbot.core.mail.enabled\":\"DoNotLogThisPassword\"}}");
        List<String> lines = runFailedStartup(null, true);
        assertThat(lines).anyMatch(line -> line.contains("ERROR") && line.contains("配置中心启动属性存在类型转换异常，请处理后重启 StarBot"))
                .noneMatch(line -> line.contains("DoNotLogThisPassword") || line.stripLeading().startsWith("at "));
    }

    /**
     * 自动切换或因配置中心关闭而退出时，只输出一条包含实际原因的提示
     * @param editing 是否手动指定独立配置模式
     * @param configEnabled 是否启用配置中心
     * @param conflicts 是否存在未解决的配置冲突
     * @param duplicates 是否存在重复的 Spring 属性
     */
    @ParameterizedTest
    @CsvSource({"false, true, true, false", "false, true, true, true", "true, true, true, true",
            "false, false, true, false", "false, false, false, true", "false, false, true, true"})
    void reportsActualReasonsWhenConfigurationBlocksNormalStartup(boolean editing, boolean configEnabled, boolean conflicts,
                                                                  boolean duplicates) throws Exception {
        // 准备两个给同一配置项提供不同建议值的测试插件
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        for (int value : List.of(1, 2)) {
            String name = "conflict-" + value;
            try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(plugins.resolve(name + ".jar")))) {
                Map<String, String> resources = Map.of(
                        "plugin.json", JSONObject.of("groupId", "test", "artifactId", name, "name", name).toJSONString(),
                        "config/config.json", """
                                {"title":"%s","basePath":["starbot","%s"],"groups":[{"id":"settings","title":"设置","target":"advanced",
                                 "fields":[{"key":"example.conflict","type":"integer","suggestedValue":%d}]}]}
                                """.formatted(name, name, value));
                for (Map.Entry<String, String> resource : resources.entrySet()) {
                    jar.putNextEntry(new JarEntry(resource.getKey()));
                    jar.write(resource.getValue().getBytes(StandardCharsets.UTF_8));
                    jar.closeEntry();
                }
            }
        }

        // 使用无法解析的监听地址检查独立模式和自动切换提示
        Path data = Files.createDirectories(directory.resolve("data"));
        JSONObject advanced = duplicates
                ? JSONObject.of("example.server", JSONObject.of("host-name", "localhost"), "example.server.host-name", "backup")
                : new JSONObject();
        if (!conflicts) {
            advanced.put("example.conflict", 1);
        }
        Files.writeString(data.resolve("config.json"), """
                {"starbot":{"core":{"config-center":{"enabled":%s}}},"advanced":%s}
                """.formatted(configEnabled, advanced));
        List<String> lines = runFailedStartup(null, editing, "--server.address=invalid/address", "--server.port=0");
        if (configEnabled) {
            assertThat(lines).anyMatch(line -> line.contains("无法解析监听地址"));
        }
        if (duplicates) {
            assertThat(lines).anyMatch(line -> line.contains("ERROR") && line.contains("存在重复配置的 Spring 属性 example.server.host-name："));
        }
        String outcome = configEnabled ? "已切换至独立配置中心模式启动" : "且配置中心已关闭";
        List<String> summaries = lines.stream().filter(line -> line.contains(outcome)).toList();
        if (!editing || !configEnabled) {
            assertThat(summaries).singleElement().satisfies(summary -> {
                assertThat(summary).contains("ERROR", "重启 StarBot");
                assertThat(summary.contains("未解决的配置冲突")).isEqualTo(conflicts);
                assertThat(summary.contains("重复的 Spring 属性")).isEqualTo(duplicates);
            });
        } else {
            assertThat(summaries).isEmpty();
        }
    }

    /**
     * 检查配置类冲突单独出现或同时存在其他错误时的修复提示
     * @param enabled 是否启用配置中心
     * @param invalid 是否同时存在配置项校验错误和重复的 Spring 属性
     */
    @ParameterizedTest
    @CsvSource({"true,false", "true,true", "false,false", "false,true"})
    void reportsConfigurationClassConflicts(boolean enabled, boolean invalid) throws Exception {
        // 两个插件为同一配置前缀声明不同的配置类
        Path plugins = Files.createDirectory(directory.resolve("plugins"));
        for (String name : List.of("first", "second")) {
            writeStartupJar(plugins.resolve(name + ".jar"), Map.of("plugin.json", """
                    {"groupId":"test","artifactId":"%s"}
                    """.formatted(name), "config/config.json", """
                    {"title":"%s","basePath":["starbot","example"],"configurationClass":"example.%s","groups":[]}
                    """.formatted(name, name)));
        }

        // 使用无效的监听地址让独立配置中心在输出提示后退出
        JSONObject core = JSONObject.of("config-center", JSONObject.of("enabled", enabled));
        JSONObject document = JSONObject.of("starbot", JSONObject.of("core", core));
        if (invalid) {
            core.put("network", JSONObject.of("connect-timeout", 601));
            document.put("advanced", JSONObject.of("example.server", JSONObject.of("port", 1), "example.server.port", 2));
        }
        Files.writeString(Files.createDirectory(directory.resolve("data")).resolve("config.json"), document.toJSONString());
        List<String> lines = runFailedStartup(null, false, "--server.address=invalid/address", "--server.port=0");

        // 检查合并后的原因和修复方式
        String reason = invalid ? "存在配置项校验错误、重复的 Spring 属性和配置类声明冲突" : "存在配置类声明冲突";
        String action = enabled ? "已切换至独立配置中心模式启动，请处理后重启 StarBot"
                : invalid ? "且配置中心已关闭，请修正 data/config.json 并移除对应插件后重启 StarBot"
                : "且配置中心已关闭，请移除对应插件后重启 StarBot";
        assertThat(lines).anyMatch(line -> line.contains("ERROR") && line.contains(reason + "，" + action));
    }

    /**
     * 端口建议存在冲突时，独立配置中心要求明确指定端口
     */
    @Test
    void rejectsUnresolvedPortConflictInIndependentMode() throws Exception {
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(plugins.resolve("port-conflict.jar")))) {
            jar.putNextEntry(new JarEntry("plugin.json"));
            jar.write("""
                    {"groupId":"test","artifactId":"port-conflict","name":"端口冲突测试"}
                    """.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
            jar.putNextEntry(new JarEntry("config/config.json"));
            jar.write("""
                    {"title":"端口冲突测试","basePath":["starbot","port-conflict"],"groups":[{
                      "id":"settings","title":"设置","target":"advanced",
                      "fields":[{"key":"server.port","type":"integer","suggestedValue":9091}]
                    }]}
                    """.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        assertThat(runFailedStartup(null, true)).anyMatch(line -> line.contains("监听端口存在配置冲突"))
                .noneMatch(line -> line.contains("配置中心：http"));
    }

    /**
     * 监听端口已被占用时，独立配置中心报告绑定失败并退出
     */
    @Test
    void reportsOccupiedPortInIndependentMode() throws Exception {
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            List<String> lines = runFailedStartup(null, true, "--server.address=127.0.0.1", "--server.port=" + occupied.getLocalPort());
            assertThat(lines).anyMatch(line -> line.contains("无法绑定监听端口"))
                    .noneMatch(line -> line.contains("配置中心：http"));
        }
    }

    /**
     * 检查已有依赖失败时，普通启动和独立配置模式都在读取配置前退出
     * @param editing 是否显式启动独立配置中心
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void exitsWhenCheckingExistingDependenciesFails(boolean editing) throws Exception {
        Path classpathRoot = directory.resolve("runtime");
        Path metaInf = Files.createDirectories(classpathRoot.resolve("META-INF"));
        Files.writeString(metaInf.resolve("starbot-runtime-libraries.tsv"), "invalid manifest");
        Path config = Files.createDirectories(directory.resolve("data")).resolve("config.json");
        Files.writeString(config, "{");

        assertThat(runFailedStartup(classpathRoot, editing, "--server.address=127.0.0.1", "--server.port=0"))
                .anyMatch(line -> line.contains("检查插件依赖失败"))
                .anyMatch(line -> line.contains("StarBot 核心依赖列表格式错误，请检查启动包完整性"))
                .noneMatch(line -> line.contains("配置中心：http") || line.contains("配置文件格式错误")
                        || line.contains("Started StarBotCoreApplication"));
        assertThat(Files.readString(config)).isEqualTo("{");
    }

    /**
     * 配置文件格式错误时自动进入独立配置中心的原文修复模式
     * @param raw 配置文件原文
     * @param editorMessage 原文编辑器中的错误提示
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"password":"DoNotLogThisPassword","broken": | JSON 格式错误
            {"advanced":{"server.port":0,}} | JSON 格式错误
            [] | 配置文件根节点必须是 JSON 对象
            """)
    void opensIndependentEditorForInvalidJson(String raw, String editorMessage) throws Exception {
        Path config = Files.createDirectories(directory.resolve("data")).resolve("config.json");
        Files.writeString(config, raw);
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        writeStartupJar(plugins.resolve("fixture.jar"), Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"fixture","name":"Fixture","version":"1.0"}
                        """,
                "dependency.json", """
                        {"dependencies":[{"groupId":"test","artifactId":"missing-library","version":"1.0"}]}
                        """));
        AtomicInteger requests = new AtomicInteger();
        HttpServer repository = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        repository.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(404, -1);
            }
        });
        repository.start();
        try {
            verifyInvalidJsonRecovery(config, raw, editorMessage, repository.getAddress().getPort());
            assertThat(requests).hasValue(0);
        } finally {
            repository.stop(0);
        }
    }

    /**
     * 配置校验失败时自动启动独立配置中心，页面可以读取原文及错误字段的路径
     * @param editing 是否显式启动配置中心
     * @param core Core 配置片段
     * @param advanced 高级配置片段
     * @param path 预期的错误字段路径
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            false | "network":{"connect-timeout":601} | "server.address":"127.0.0.1" | ["starbot","core","network","connect-timeout"]
            false | "network":[] | "server.address":"127.0.0.1" | ["starbot","core","network"]
            false | "network-thread":{"core-pool-size":8,"max-pool-size":1} | "server.address":"127.0.0.1" | ["starbot","core","network-thread","core-pool-size"]
            false | "config-center":{"enabled":"invalid"} | "server.address":"127.0.0.1" | ["starbot","core","config-center","enabled"]
            false | "cache":{"type":"redis"} | "server.address":"127.0.0.1" | ["starbot","core","cache","type"]
            false | "network":{} | "server.address":"invalid/address","server.port":65536 | ["advanced","server.address"]
            false | "network":{} | "server":{"address":"127.0.0.1","port":65536} | ["advanced","server.port"]
            true | "network":{} | "server.address":"invalid/address","server.port":65536 | ["advanced","server.address"]
            """)
    void opensIndependentEditorForInvalidConfiguration(boolean editing, String core, String advanced, String path) throws Exception {
        Path config = Files.createDirectories(directory.resolve("data")).resolve("config.json");
        String password = "TestConfigPage-2026!";
        JSONObject fields = JSON.parseObject("{" + core + "}");
        fields.computeIfAbsent("config-center", key -> new JSONObject());
        fields.getJSONObject("config-center").put("password", ConfigPasswordUtil.encode(password));
        String raw = """
                {"starbot":{"core":%s},"advanced":{%s}}
                """.formatted(fields, advanced);
        Files.writeString(config, raw);
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = ProcessHandle.current().info().command().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8", "-cp", classpath, ConfigCenterTestProcess.class.getName(), "--server.port=0"));
        if (editing) {
            command.add("--config");
        }
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile()).redirectErrorStream(true).start();
        try (BufferedReader output = process.inputReader(StandardCharsets.UTF_8)) {
            try {
                List<String> startupMessages = new ArrayList<>();
                String address = awaitEditorAddress(output, startupMessages);
                assertThat(startupMessages.stream().anyMatch(line -> line.contains("配置项校验错误") && line.contains("已切换至独立配置中心模式启动")))
                        .isEqualTo(!editing);
                HttpResponse<String> document = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(address + "/api/document"))
                        .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + password).build(), HttpResponse.BodyHandlers.ofString());
                assertThat(document.statusCode()).isEqualTo(200);
                JSONObject body = JSON.parseObject(document.body());
                assertThat(body.getString("raw")).isEqualTo(raw);
                assertThat(body.getJSONArray("errors").toJSONString()).contains(path);
                assertThat(body).doesNotContainKey("rawRecovery");
                assertThat(Files.readString(config)).isEqualTo(raw);
            } finally {
                process.getOutputStream().close();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
        assertThat(process.exitValue()).isZero();
    }

    /**
     * 配置校验失败且配置中心已关闭时，启动进程报错退出
     */
    @Test
    void exitsForInvalidConfigurationWhenEditorIsDisabled() throws Exception {
        Path config = Files.createDirectories(directory.resolve("data")).resolve("config.json");
        Files.writeString(config, """
                {"starbot":{"core":{"config-center":{"enabled":false},"network":{"connect-timeout":601}}}}
                """);
        assertThat(runFailedStartup(null, false)).anyMatch(line -> line.contains("配置项校验错误") && line.contains("配置中心已关闭"))
                .noneMatch(line -> line.contains("配置中心：http"));
    }

    /**
     * 验证仅使用已有依赖时保留配置中心的密码重置提示
     * @param configurationRequested 是否显式启动独立配置中心
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesPasswordResetAfterPreparingLocalPluginLibraries(boolean configurationRequested) throws Exception {
        // 准备无效的密码摘要和缺少依赖的插件
        Path config = Files.createDirectories(directory.resolve("data")).resolve("config.json");
        Files.writeString(config, """
                {"starbot":{"core":{"config-center":{"password":"Invalid-Password-Hash"},"network":{"connect-timeout":601}}}}
                """);
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        writeStartupJar(plugins.resolve("fixture.jar"), Map.of(
                "plugin.json", """
                        {"groupId":"test","artifactId":"fixture","name":"Fixture","version":"1.0"}
                        """,
                "dependency.json", """
                        {"dependencies":[{"groupId":"test","artifactId":"missing-library","version":"1.0"}]}
                        """));
        Files.writeString(config.resolveSibling("datasource.json"), "[]");

        // 启动独立配置中心或触发配置修复
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = ProcessHandle.current().info().command().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8", "-cp", classpath,
                ConfigCenterTestProcess.class.getName(), "--server.address=127.0.0.1", "--server.port=0"));
        if (configurationRequested) {
            command.add("--config");
        }
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        try (BufferedReader output = process.inputReader(StandardCharsets.UTF_8)) {
            try {
                // 检查插件缺项诊断和登录页的密码重置提示
                List<String> startupMessages = new ArrayList<>();
                String address = awaitEditorAddress(output, startupMessages);
                assertThat(startupMessages).anyMatch(line -> line.contains("缺少 test:missing-library 依赖"));
                assertThat(startupMessages).noneMatch(line -> line.contains("Started StarBotCoreApplication"));
                HttpResponse<String> page = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(address + "/"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                assertThat(page.statusCode()).isEqualTo(200);
                assertThat(page.body()).contains("访问密码已重置，请使用 StarBot 控制台中的随机密码登录");
            } finally {
                process.getOutputStream().close();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
        assertThat(process.exitValue()).isZero();
    }

    /**
     * 验证插件默认值、两轮配置校验和组件注册诊断
     * @param configurationRequested 是否显式启动独立配置中心
     * @param firstRoundInvalid 首轮无效的配置类型
     * @param secondRoundInvalid 缺少依赖的插件配置是否无效
     */
    @ParameterizedTest
    @CsvSource({"false,none,false", "true,none,true", "false,plugin,true", "false,core,true", "false,none,true"})
    void preparesPluginDefaultsAndDownloadsLibrariesAccordingToStartupMode(boolean configurationRequested, String firstRoundInvalid,
                                                                            boolean secondRoundInvalid) throws Exception {
        // 准备带有默认值的插件、缺依赖的插件和本地 Maven 仓库
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        writeStartupJar(plugins.resolve("defaults.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"defaults","name":"Defaults","version":"1.0"}
                """, "config/config.json", """
                {"title":"测试配置","basePath":["starbot","audit-defaults"],"configurationClass":"%s","groups":[
                  {"id":"settings","title":"配置","fields":[{"key":"value","type":"string","required":true,
                    "options":[{"label":"就绪","value":"ready"}]}]}
                ]}
                """.formatted(PluginDefaults.class.getName())));
        writeStartupJar(plugins.resolve("needs-library.jar"), Map.of("plugin.json", """
                {"groupId":"test","artifactId":"needs-library","name":"Needs library","version":"1.0"}
                """, "dependency.json", """
                {"dependencies":[{"groupId":"test","artifactId":"startup-library","version":"1.0"}]}
                """, "config/config.json", """
                {"title":"下载后配置","basePath":["starbot","audit-needs-library"],"groups":[
                  {"id":"settings","title":"配置","fields":[{"key":"enabled","type":"boolean"}]}
                ]}
                """));
        if (!configurationRequested && "none".equals(firstRoundInvalid) && !secondRoundInvalid) {
            writeClassLoaderProbe(plugins.resolve("class-loader-probe.jar"));
        }
        Path library = directory.resolve("startup-library.jar");
        writeStartupJar(library, Map.of("fixture.txt", "Startup library"));
        byte[] bytes = Files.readAllBytes(library);
        String libraryPath = "/test/startup-library/1.0/startup-library-1.0.jar";
        AtomicInteger requests = new AtomicInteger();
        HttpServer repository = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        repository.createContext(libraryPath, exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        repository.start();
        try {
            // 根据本次模式启动 StarBot
            String mirror = "http://127.0.0.1:" + repository.getAddress().getPort();
            Path config = Files.createDirectories(directory.resolve("data")).resolve("config.json");
            JSONObject starbot = JSONObject.of("core", JSONObject.of("plugin", JSONObject.of("maven-base-urls", List.of(mirror))));
            if ("plugin".equals(firstRoundInvalid)) {
                starbot.put("audit-defaults", JSONObject.of("value", "invalid"));
            } else if ("core".equals(firstRoundInvalid)) {
                starbot.getJSONObject("core").put("network", JSONObject.of("connect-timeout", 601));
            }
            if (secondRoundInvalid) {
                starbot.put("audit-needs-library", JSONObject.of("enabled", "invalid"));
                starbot.getJSONObject("core").put("config-center", JSONObject.of("password", "Invalid-Password-Hash"));
            }
            Files.writeString(config, JSONObject.of("starbot", starbot).toJSONString());
            Files.writeString(config.resolveSibling("datasource.json"), "[]");
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            String java = ProcessHandle.current().info().command().orElseThrow();
            List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8", "-cp", classpath,
                    ConfigCenterTestProcess.class.getName(), "--server.address=127.0.0.1", "--server.port=0"));
            if (configurationRequested) {
                command.add("--config");
            }
            Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
            try (BufferedReader output = process.inputReader(StandardCharsets.UTF_8)) {
                try {
                    // 读取配置中心的校验结果和插件诊断
                    List<String> startupMessages = new ArrayList<>();
                    String address = awaitEditorAddress(output, startupMessages);
                    String password = awaitStartupValue(output, startupMessages, Pattern.compile("配置中心访问密码：([A-Za-z0-9]{32})"));
                    HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(address + "/api/bootstrap"))
                            .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + password).build(), HttpResponse.BodyHandlers.ofString());
                    assertThat(response.statusCode()).isEqualTo(200);
                    JSONObject body = JSON.parseObject(response.body());

                    // 检查下载次数、配置错误和组件注册诊断
                    Path downloaded = directory.resolve("plugins-lib" + libraryPath);
                    var errors = body.getJSONObject("document").getJSONArray("errors").toJavaList(JSONObject.class);
                    JSONObject pluginConfiguration = body.getJSONArray("meta").toJavaList(JSONObject.class).stream()
                            .filter(module -> "test:needs-library".equals(module.getString("id"))).findFirst().orElseThrow();
                    if (configurationRequested || !"none".equals(firstRoundInvalid)) {
                        assertThat(pluginConfiguration.getString("disabledReason")).isEqualTo("缺少 test:startup-library 依赖");
                        if ("plugin".equals(firstRoundInvalid)) {
                            assertThat(errors).singleElement().satisfies(issue -> assertThat(issue.getJSONArray("path"))
                                    .containsExactly("starbot", "audit-defaults", "value"));
                        } else if ("core".equals(firstRoundInvalid)) {
                            assertThat(errors).singleElement().satisfies(issue -> assertThat(issue.getJSONArray("path"))
                                    .containsExactly("starbot", "core", "network", "connect-timeout"));
                        } else {
                            assertThat(errors).isEmpty();
                        }
                        assertThat(startupMessages).noneMatch(line -> line.contains("Started StarBotCoreApplication"));
                        assertThat(requests).hasValue(0);
                        assertThat(downloaded).doesNotExist();
                    } else {
                        assertThat(requests).hasValue(1);
                        assertThat(startupMessages).contains("已下载 1/1 个 插件依赖");
                        assertThat(Files.readAllBytes(downloaded)).isEqualTo(bytes);
                        assertThat(pluginConfiguration).doesNotContainKey("disabledReason");
                        if (secondRoundInvalid) {
                            assertThat(errors).singleElement().satisfies(issue -> assertThat(issue.getJSONArray("path"))
                                    .containsExactly("starbot", "audit-needs-library", "enabled"));
                            assertThat(startupMessages).anyMatch(line -> line.contains("已切换至独立配置中心模式启动"))
                                    .noneMatch(line -> line.contains("Started StarBotCoreApplication"));
                            HttpResponse<String> login = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(address + "/"))
                                    .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                            assertThat(login.statusCode()).isEqualTo(200);
                            assertThat(login.body()).contains("访问密码已重置，请使用 StarBot 控制台中的随机密码登录");
                        } else {
                            assertThat(errors).isEmpty();
                            assertThat(startupMessages).anyMatch(line -> line.contains("Started StarBotCoreApplication"))
                                    .contains("插件 Bean 类加载器验证通过")
                                    .noneMatch(line -> line.contains("已切换至独立配置中心模式启动") || line.contains("缺少 test:startup-library 依赖"));
                            assertThat(body.getJSONArray("diagnostics").toJavaList(JSONObject.class)).anySatisfy(issue -> assertThat(issue)
                                    .containsEntry("source", "needs-library.jar")
                                    .containsEntry("phase", "组件注册")
                                    .containsEntry("message", "插件未加载，无可注册的组件"));
                        }
                    }
                } finally {
                    process.getOutputStream().close();
                    if (!process.waitFor(10, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        process.waitFor(10, TimeUnit.SECONDS);
                    }
                }
            }
            assertThat(process.exitValue()).isZero();
        } finally {
            repository.stop(0);
        }
    }

    /**
     * 重复属性可在独立配置中心修正，保存时仍检查两处重复位置
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void opensIndependentEditorForDuplicateSpringProperties(boolean explicitConfigMode) throws Exception {
        Path data = Files.createDirectories(directory.resolve("data"));
        Path config = data.resolve("config.json");
        String password = "TestConfigPage-2026!";
        String raw = """
                {"starbot":{"core":{"config-center":{"password":"%s"}}},
                 "advanced":{"server":{"port":9001,"address":"192.0.2.10"},"server.address":"192.0.2.11","server.port":9002,
                             "example.server":{"host-name":"localhost"},"example.server.host-name":"backup"}}
                """.formatted(ConfigPasswordUtil.encode(password));
        Files.writeString(config, raw);
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = ProcessHandle.current().info().command().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8", "-cp", classpath, ConfigCenterTestProcess.class.getName(),
                "--server.address=127.0.0.1", "--server.port=0"));
        if (explicitConfigMode) {
            command.add("--config");
        }
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile()).redirectErrorStream(true).start();
        try (var output = process.inputReader(StandardCharsets.UTF_8)) {
            try {
                // 根据启动输出访问独立配置中心，确认原文和重复位置均可读取
                String address = awaitEditorAddress(output, new ArrayList<>());
                assertThat(URI.create(address).getPort()).isPositive().isNotEqualTo(7827);
                HttpClient client = HttpClient.newHttpClient();
                HttpResponse<String> document = client.send(HttpRequest.newBuilder(URI.create(address + "/api/document"))
                        .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + password).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(document.statusCode()).isEqualTo(200);
                JSONObject body = JSON.parseObject(document.body());
                assertThat(body.getString("raw")).isEqualTo(raw);
                assertThat(body.getJSONArray("errors").toJSONString()).contains(
                        "[\"advanced\",\"example.server\",\"host-name\"]", "[\"advanced\",\"example.server.host-name\"]",
                        "[\"advanced\",\"server\",\"address\"]", "[\"advanced\",\"server.address\"]",
                        "[\"advanced\",\"server\",\"port\"]", "[\"advanced\",\"server.port\"]");

                // 重复属性仍无法保存，删除其中一处后可以保存
                URI save = URI.create(address + "/api/save");
                for (String draft : List.of(raw, "{\"advanced\":{\"example.server.host-name\":\"backup\"}}")) {
                    HttpResponse<String> saved = client.send(HttpRequest.newBuilder(save).timeout(Duration.ofSeconds(5))
                            .header("Authorization", "Bearer " + password).header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JSONObject.of("raw", draft).toJSONString())).build(),
                            HttpResponse.BodyHandlers.ofString());
                    if (draft.equals(raw)) {
                        assertThat(saved.statusCode()).isEqualTo(422);
                        assertThat(Files.readString(config)).isEqualTo(raw);
                    } else {
                        assertThat(saved.statusCode()).isEqualTo(200);
                        assertThat(Files.readString(config)).contains("backup").doesNotContain("localhost");
                    }
                }
            } finally {
                process.getOutputStream().close();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
        assertThat(process.exitValue()).isZero();
    }

    /**
     * 插件配置页和校验跟随依赖状态，三种启动模式均读取 Spring JSON 环境变量
     * @param editing 是否以独立配置模式启动
     * @param libraryAvailable 所需运行库是否已放入本地
     */
    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true"})
    void validatesPluginConfigurationWhenDependenciesAreAvailable(boolean editing, boolean libraryAvailable) throws Exception {
        // 准备一个缺少运行库的插件和一个依赖该插件的插件
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        Map<String, String> dependencies = Map.of(
                "base", "{\"dependencies\":[{\"groupId\":\"test\",\"artifactId\":\"missing-library\",\"version\":\"1.0\"}]}",
                "extension", "{\"plugins\":[{\"groupId\":\"test\",\"artifactId\":\"base\",\"version\":\"1.0\"}]}");
        for (Map.Entry<String, String> plugin : dependencies.entrySet()) {
            String name = plugin.getKey();
            writeStartupJar(plugins.resolve(name + ".jar"), Map.of(
                    "plugin.json", JSONObject.of("groupId", "test", "artifactId", name, "name", name, "version", "1.0").toJSONString(),
                    "dependency.json", plugin.getValue(),
                    "config/config.json", """
                            {"title":"%s","basePath":["starbot","%s"],"groups":[
                              {"id":"settings","title":"配置","fields":[{"key":"enabled","type":"boolean"}],
                               "actions":[{"id":"sample","label":"测试","handler":"test.actions.MissingHandler"}]},
                              {"id":"advanced","title":"高级配置","target":"advanced",
                               "fields":[{"key":"fixtures.%s.enabled","type":"boolean","suggestedValue":false}]}
                            ]}
                            """.formatted(name, name, name)));
        }
        if (libraryAvailable) {
            Path library = Files.createDirectories(directory.resolve("plugins-lib/test/missing-library/1.0"))
                    .resolve("missing-library-1.0.jar");
            writeStartupJar(library, Map.of("fixture.txt", "Plugin library"));
        }

        // 启动配置中心并读取页面元数据
        String password = "PluginConfig-2026!";
        Files.writeString(directory.resolve("application.properties"), "spring.config.import=file:missing-properties.conf\n");
        Files.writeString(directory.resolve("application.yml"), "spring:\n  config:\n    import: file:missing-yaml.conf\n");
        Path data = Files.createDirectories(directory.resolve("data"));
        Files.writeString(data.resolve("datasource.json"), "[]");
        Files.writeString(data.resolve("config.json"), """
                {"starbot":{"core":{"config-center":{"password":"%s"}},"base":{"enabled":"invalid"}},
                 "advanced":{"fixtures.base.enabled":"invalid","fixtures":{"base":{"enabled":"duplicate"}}}}
                """.formatted(ConfigPasswordUtil.encode(password)));
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = ProcessHandle.current().info().command().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8", "-cp", classpath, ConfigCenterTestProcess.class.getName(),
                "--server.address=127.0.0.1", "--starbot.core.plugin.maven-base-urls=http://127.0.0.1:1"));
        if (editing) {
            command.add("--config");
        }
        Path output = directory.resolve("config-startup.log");
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
                .redirectOutput(output.toFile());
        builder.environment().put("SPRING_APPLICATION_JSON", "{\"server\":{\"port\":0}}");
        Process process = builder.start();
        try {
            Pattern addressPattern = Pattern.compile("配置中心：(http://127\\.0\\.0\\.1:\\d+/config)");
            String address = await().atMost(Duration.ofSeconds(20)).until(() -> {
                Matcher matcher = addressPattern.matcher(Files.readString(output));
                return matcher.find() ? matcher.group(1) : null;
            }, Objects::nonNull);
            assertThat(URI.create(address).getPort()).isNotEqualTo(7827);
            HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(address + "/api/bootstrap"))
                    .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + password).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            JSONObject body = JSON.parseObject(response.body());
            assertThat(body.getBooleanValue("beanActionsAvailable")).isEqualTo(!editing && !libraryAvailable);
            List<JSONObject> modules = body.getJSONArray("meta").toJavaList(JSONObject.class).stream()
                    .filter(module -> module.getString("id").startsWith("test:")).toList();
            assertThat(modules).extracting(module -> module.getString("id")).containsExactly("test:base", "test:extension");
            JSONObject document = body.getJSONObject("document");
            assertThat(document.getJSONObject("data").getJSONObject("starbot").getJSONObject("base"))
                    .containsEntry("enabled", "invalid");
            if (libraryAvailable) {
                assertThat(modules).allSatisfy(module -> assertThat(module).doesNotContainKey("disabledReason"));
                assertThat(document.getJSONArray("errors").toJavaList(JSONObject.class))
                        .anySatisfy(error -> assertThat(error.getJSONArray("path")).containsExactly("starbot", "base", "enabled"));
            } else {
                assertThat(modules).extracting(module -> module.getString("disabledReason"))
                        .containsExactly("缺少 test:missing-library 依赖", "前置插件 test:base 不可用");
                assertThat(document.getJSONArray("errors")).isEmpty();
                HttpResponse<String> action = client.send(HttpRequest.newBuilder(URI.create(address + "/api/action"))
                        .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + password)
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("""
                                {"module":"test:base","group":"settings","action":"sample","configuration":{}}
                                """)).build(), HttpResponse.BodyHandlers.ofString());
                assertThat(action.statusCode()).isEqualTo(409);
                assertThat(action.body()).contains("缺少 test:missing-library 依赖");
                assertThat(body.getJSONArray("diagnostics").toJavaList(JSONObject.class)).filteredOn(issue -> "warning".equals(issue.getString("severity"))
                                && !issue.getBooleanValue("blocking") && "依赖准备".equals(issue.getString("phase")))
                        .extracting(issue -> issue.getString("source") + " " + issue.getString("message"))
                        .contains("base.jar 插件未加载，缺少 test:missing-library 依赖", "extension.jar 插件未加载，前置插件 test:base 不可用");
            }
        } catch (IOException e) {
            throw new AssertionError(Files.readString(output), e);
        } finally {
            process.getOutputStream().close();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
        assertThat(process.exitValue()).isZero();
    }

    /**
     * 验证损坏配置能通过独立配置中心读取并修复
     * @param config 配置文件路径
     * @param raw 配置文件原文
     * @param editorMessage 原文编辑器中的错误提示
     * @param repositoryPort 测试 Maven 仓库端口
     */
    private void verifyInvalidJsonRecovery(Path config, String raw, String editorMessage, int repositoryPort) throws Exception {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = ProcessHandle.current().info().command().orElseThrow();
        Process process = new ProcessBuilder(java, "-Dfile.encoding=UTF-8", "-cp", classpath, ConfigCenterTestProcess.class.getName(),
                "--server.port=0", "--starbot.core.plugin.maven-base-urls=http://127.0.0.1:" + repositoryPort)
                .directory(directory.toFile()).redirectErrorStream(true).start();
        try (BufferedReader output = process.inputReader(StandardCharsets.UTF_8)) {
            try {
                // 从控制台获取恢复入口和本次启动的随机密码
                List<String> startupMessages = new ArrayList<>();
                String address = awaitEditorAddress(output, startupMessages);
                String password = awaitStartupValue(output, startupMessages, Pattern.compile("配置中心访问密码：([A-Za-z0-9]{32})"));
                assertThat(startupMessages).anyMatch(line -> line.contains("ERROR")
                                && line.contains("配置文件格式错误，已切换至独立配置中心模式启动，请处理后重启 StarBot"))
                        .noneMatch(line -> line.contains("DoNotLogThisPassword") || line.contains("Started StarBotCoreApplication")
                                || line.stripLeading().startsWith("at "));

                // 读取损坏的原文，再通过配置中心保存修正后的配置
                HttpClient client = HttpClient.newHttpClient();
                HttpResponse<String> document = client.send(HttpRequest.newBuilder(URI.create(address + "/api/document"))
                        .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + password).build(), HttpResponse.BodyHandlers.ofString());
                assertThat(document.statusCode()).isEqualTo(200);
                JSONObject body = JSON.parseObject(document.body());
                assertThat(body.getBooleanValue("rawRecovery")).isTrue();
                assertThat(body.getString("raw")).isEqualTo(raw);
                assertThat(body.getString("error")).contains(editorMessage);
                assertThat(Files.readString(config)).isEqualTo(raw);

                String corrected = "{\"advanced\":{\"server.port\":0}}";
                HttpResponse<String> saved = client.send(HttpRequest.newBuilder(URI.create(address + "/api/save")).timeout(Duration.ofSeconds(5))
                        .header("Authorization", "Bearer " + password).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSONObject.of("raw", corrected).toJSONString())).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(saved.statusCode()).isEqualTo(200);
                assertThat(JSON.parseObject(saved.body()).getJSONObject("document").getBooleanValue("rawRecovery")).isTrue();
                assertThat(JSON.parseObject(Files.readString(config))).isEqualTo(JSON.parseObject(corrected));
            } finally {
                process.getOutputStream().close();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
        assertThat(process.exitValue()).isZero();
    }

    /**
     * 等待配置中心输出访问地址，记录此前的启动日志
     * @param output 启动进程的输出
     * @param messages 接收访问地址之前的日志
     * @return 配置中心访问地址
     */
    private String awaitEditorAddress(BufferedReader output, List<String> messages) throws Exception {
        return awaitStartupValue(output, messages, Pattern.compile("配置中心：(http://127\\.0\\.0\\.1:\\d+/config)"));
    }

    /**
     * 生成用于检查 Spring Bean 类加载器的插件
     * @param file 插件路径
     */
    private void writeClassLoaderProbe(Path file) throws IOException {
        // 编译只放入插件 JAR 的配置类
        Path classes = Files.createDirectory(directory.resolve("probe-classes"));
        Path source = Files.writeString(directory.resolve("PluginClassLoaderProbe.java"), """
                package test.probe;

                import com.starlwr.bot.core.plugin.StarBotComponent;
                import org.springframework.beans.factory.BeanClassLoaderAware;
                import org.springframework.context.annotation.Bean;

                @StarBotComponent
                public class PluginClassLoaderProbe implements BeanClassLoaderAware {
                    @Override
                    public void setBeanClassLoader(ClassLoader classLoader) {
                        if (classLoader != getClass().getClassLoader()) {
                            throw new IllegalStateException("插件组件与 Bean 工厂的类加载器不一致");
                        }
                    }

                    @Bean
                    public String pluginClassLoaderProbeResult() {
                        System.out.println("插件 Bean 类加载器验证通过");
                        return getClass().getClassLoader().getName();
                    }
                }
                """);
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-encoding", "UTF-8", "-proc:none", "-classpath", classpath,
                "-d", classes.toString(), source.toString())).isZero();

        // 写入插件元数据和编译后的类文件
        String classEntry = "test/probe/PluginClassLoaderProbe.class";
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(file))) {
            jar.putNextEntry(new JarEntry("plugin.json"));
            jar.write(JSONObject.of("groupId", "test", "artifactId", "class-loader-probe").toJSONString().getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
            jar.putNextEntry(new JarEntry(classEntry));
            Files.copy(classes.resolve(classEntry), jar);
            jar.closeEntry();
        }
    }

    /**
     * 将测试元数据写入插件
     * @param file 插件路径
     * @param entries 插件条目映射
     */
    private void writeStartupJar(Path file, Map<String, String> entries) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
    }

    /**
     * 等待启动日志中的指定值
     * @param output 启动进程的输出
     * @param messages 接收匹配前的日志
     * @param pattern 用第一个捕获组提取启动信息的表达式
     * @return 匹配到的值
     */
    private String awaitStartupValue(BufferedReader output, List<String> messages, Pattern pattern) throws Exception {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String line;
                while ((line = output.readLine()) != null) {
                    Matcher matcher = pattern.matcher(line);
                    if (matcher.find()) {
                        return matcher.group(1);
                    }
                    messages.add(line);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            throw new AssertionError(String.join(System.lineSeparator(), messages));
        }).get(20, TimeUnit.SECONDS);
    }

    /**
     * 启动会以错误退出的测试进程并读取输出
     * @param classpathRoot 优先查找类和资源的目录
     * @param editing 是否以独立配置模式启动
     * @param args 附加启动参数
     * @return 进程输出列表
     */
    private List<String> runFailedStartup(Path classpathRoot, boolean editing, String... args) throws Exception {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        if (classpathRoot != null) {
            classpath = classpathRoot + File.pathSeparator + classpath;
        }
        String java = ProcessHandle.current().info().command().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8", "-cp", classpath, StarBotCoreApplication.class.getName()));
        if (editing) {
            command.add("--config");
        }
        command.addAll(List.of(args));
        Path output = directory.resolve("startup-output.log");
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
                .redirectOutput(output.toFile()).start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isEqualTo(1);
            return Files.readAllLines(output);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
