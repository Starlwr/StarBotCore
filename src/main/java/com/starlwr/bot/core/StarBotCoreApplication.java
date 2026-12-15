package com.starlwr.bot.core;

import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.bootstrap.StarBotBanner;
import com.starlwr.bot.core.bootstrap.StarBotLibraryDownloader;
import com.starlwr.bot.core.config.ConfigGetterPostProcessor;
import com.starlwr.bot.core.config.ConfigService;
import com.starlwr.bot.core.config.SpringPropertyBridge;
import com.starlwr.bot.core.config.StarBotCoreProperties;
import com.starlwr.bot.core.config.service.ConfigMetaRegistry;
import com.starlwr.bot.core.config.validation.ConfigRules;
import com.starlwr.bot.core.config.web.ConfigWebEndpoint;
import com.starlwr.bot.core.config.web.StandaloneConfigCenter;
import com.starlwr.bot.core.console.StarBotConsole;
import com.starlwr.bot.core.console.StarBotShutdown;
import com.starlwr.bot.core.plugin.StarBotPluginPreparation;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.ansi.AnsiOutput;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.IgnoreErrorsBindHandler;
import org.springframework.boot.support.EnvironmentPostProcessorApplicationListener;
import org.springframework.boot.support.EnvironmentPostProcessorsFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * StarBotCore 启动类
 */
@Slf4j
@EnableAsync
@EnableRetry
@EnableScheduling
@EnableAspectJAutoProxy(exposeProxy = true)
@SpringBootApplication
public class StarBotCoreApplication {
    /**
     * 运行配置文件路径
     */
    private static final Path CONFIG_PATH = Path.of("data/config.json");

    /**
     * StarBot 启动模式
     */
    private enum StartupMode {
        NORMAL, CONFIGURATION, REPAIR, EXIT
    }

    /**
     * 启动配置
     */
    private static class StartupConfiguration {
        /**
         * StarBot 插件加载准备
         */
        private final StarBotPluginPreparation plugins;

        /**
         * 配置管理服务
         */
        private ConfigService configService;

        /**
         * 配置字段校验错误列表
         */
        private List<JSONObject> errors;

        /**
         * 配置修复原因列表
         */
        private List<String> repairReasons;

        private StartupConfiguration(StarBotPluginPreparation plugins, ConfigService configService) {
            this.plugins = plugins;
            this.configService = configService;
        }

        /**
         * 读取可用插件的默认值并检查配置是否需要修复
         */
        private void validate() {
            // 读取可加载插件的配置默认值
            configService.initializePluginDefaults(plugins.getClassLoader());

            // 读取配置文件和配置声明的校验结果
            String formatError = configService.getStartupFormatError();
            errors = formatError != null ? List.of() : configService.getStartupValidationErrors().stream()
                    .filter(error -> !"duplicateSpringProperty".equals(error.getString("code"))).toList();

            // 根据校验结果整理修复原因
            repairReasons = new ArrayList<>();
            if (formatError != null) {
                repairReasons.add("配置文件格式错误");
            } else if (CollectionUtils.isNotEmpty(errors)) {
                repairReasons.add("配置项校验错误");
            }
            if (configService.hasUnresolvedConflicts()) {
                repairReasons.add("未解决的配置冲突");
            }
            if (CollectionUtils.isNotEmpty(configService.getStartupDuplicates())) {
                repairReasons.add("重复的 Spring 属性");
            }
            if (configService.getRegistry().hasConfigurationClassConflicts()) {
                repairReasons.add("配置类声明冲突");
            }
        }

        /**
         * 判断是否需要进入配置修复模式
         * @return 是否需要进入配置修复模式
         */
        private boolean requiresRepair() {
            return CollectionUtils.isNotEmpty(repairReasons);
        }

        /**
         * 关闭配置管理服务和插件类加载器
         */
        private void close() {
            try {
                configService.destroy();
            } finally {
                closePlugins(plugins);
            }
        }
    }

    /**
     * 根据启动参数和配置状态启动 StarBot 或独立配置中心
     * @param args 启动参数
     */
    public static void main(String[] args) {
        StarBotBanner.print(args);

        // 在检查插件依赖前应用启动参数中的终端颜色设置
        Binder binder = Binder.get(SpringPropertyBridge.startupEnvironment(args, Map.of()), new IgnoreErrorsBindHandler());
        binder.bind("spring.output.ansi.enabled", AnsiOutput.Enabled.class).ifBound(AnsiOutput::setEnabled);
        binder.bind("spring.output.ansi.console-available", Boolean.class).ifBound(AnsiOutput::setConsoleAvailable);

        // 根据启动参数和配置校验结果选择启动模式
        boolean configurationRequested = ArrayUtils.contains(args, "--config");
        StartupConfiguration configuration = readStartupConfiguration(configurationRequested);
        if (configuration == null || !start(args, configurationRequested, configuration)) {
            System.exit(1);
        }
    }

    /**
     * 扫描已有插件，根据已有依赖确定可加载的插件，再读取启动配置文件
     * @param configurationRequested 是否显式启动独立配置中心
     * @return 启动配置，读取失败时返回 null
     */
    private static StartupConfiguration readStartupConfiguration(boolean configurationRequested) {
        StarBotPluginPreparation plugins = null;
        boolean configurationRead = false;
        try {
            // 扫描已有插件，检查已有依赖并确定参与校验的插件配置
            plugins = StarBotPluginPreparation.inspect(Path.of("."));
            try {
                plugins.prepareLocalLibraries();
            } catch (IOException | UncheckedIOException | SecurityException e) {
                log.error("检查插件依赖失败", e);
                return null;
            }
            ConfigMetaRegistry registry = createConfigRegistry(plugins, plugins.getDisabledConfigurations());

            // 根据配置元数据读取用户配置并注册文件监听
            try {
                ConfigService configService = createConfigService(CONFIG_PATH, registry, configurationRequested);
                configurationRead = true;
                return new StartupConfiguration(plugins, configService);
            } catch (UncheckedIOException e) {
                log.error(e.getMessage());
            } catch (RuntimeException e) {
                log.error("初始化配置管理服务失败", e);
            }
        } catch (IOException e) {
            log.error(e.getMessage());
        } catch (RuntimeException e) {
            log.error("初始化配置元数据注册表失败", e);
        } finally {
            if (!configurationRead && plugins != null) {
                closePlugins(plugins);
            }
        }
        return null;
    }

    /**
     * 准备插件配置并按启动模式启动服务
     * @param args 启动参数
     * @param configurationRequested 是否显式启动独立配置中心
     * @param configuration 启动配置
     * @return 是否成功启动服务
     */
    private static boolean start(String[] args, boolean configurationRequested, StartupConfiguration configuration) {
        boolean started = false;
        try {
            // 读取可加载插件的默认值并执行首轮校验
            configuration.validate();

            // 普通启动通过首轮校验后，下载缺少的依赖，更新可加载的插件并执行第二轮校验
            if (!configurationRequested && !configuration.requiresRepair() && downloadPluginLibrariesIfNeeded(args, configuration)) {
                refreshConfigurationIfPluginsChanged(configuration);
                configuration.validate();
            }
            configuration.plugins.logLibraryFailures();

            // 根据最终校验结果选择启动模式
            ConfigService configService = configuration.configService;
            boolean configEnabled = !Boolean.FALSE.equals(configService.get("starbot.core.config-center.enabled"));
            StartupMode mode = resolveStartupMode(configuration, configurationRequested, configEnabled);
            started = switch (mode) {
                case NORMAL -> {
                    startNormalApplication(args, configService, configuration.plugins, configEnabled);
                    yield true;
                }
                case CONFIGURATION, REPAIR -> StandaloneConfigCenter.start(args, configService,
                        configuration.plugins.getClassLoader(), configService.getStartupFormatError() != null,
                        configuration.errors, configuration::close);
                case EXIT -> false;
            };
            return started;
        } catch (IOException e) {
            log.error("准备 StarBot 插件失败", e);
            return false;
        } finally {
            if (!started) {
                configuration.close();
            }
        }
    }

    /**
     * 创建插件配置元数据注册表
     * @param plugins StarBot 插件加载准备
     * @param disabled 停用插件配置的原因映射
     * @return 配置元数据注册表
     */
    private static ConfigMetaRegistry createConfigRegistry(StarBotPluginPreparation plugins, Map<Path, String> disabled) throws IOException {
        return new ConfigMetaRegistry(plugins.getPluginMetadata(), disabled, plugins.getPluginFailures());
    }

    /**
     * 创建配置管理服务
     * @param path 配置文件路径
     * @param registry 配置元数据注册表
     * @param configurationRequested 是否显式启动独立配置中心
     * @return 配置管理服务
     */
    private static ConfigService createConfigService(Path path, ConfigMetaRegistry registry, boolean configurationRequested) {
        return new ConfigService(path, registry, new SpringPropertyBridge(registry), configurationRequested || registry.hasConfigurationClassConflicts());
    }

    /**
     * 检查下载配置，按需下载缺少的插件依赖
     * @param args 启动参数
     * @param configuration 启动配置
     * @return 是否执行了依赖下载
     */
    private static boolean downloadPluginLibrariesIfNeeded(String[] args, StartupConfiguration configuration) throws IOException {
        // 检查应用启动属性覆盖后的 Maven 仓库列表
        ConfigService configService = configuration.configService;
        Binder binder = Binder.get(SpringPropertyBridge.startupEnvironment(args, configService.getSpringProperties()));
        List<String> mavenBaseUrls;
        try {
            List<?> repositories = configService.get("starbot.core.plugin.maven-base-urls", List.class);
            List<String> configured = repositories == null ? StarBotLibraryDownloader.DEFAULT_REPOSITORIES
                    : repositories.stream().map(String.class::cast).toList();
            mavenBaseUrls = binder.bind("starbot.core.plugin.maven-base-urls", Bindable.listOf(String.class)).orElse(configured);
        } catch (BindException e) {
            mavenBaseUrls = List.of();
        }
        if (CollectionUtils.isEmpty(mavenBaseUrls) || mavenBaseUrls.stream().anyMatch(url -> !ConfigRules.isValidFormat(url, "http-base-url"))) {
            configuration.repairReasons.add("无效的 Maven 仓库地址");
            return false;
        }
        StarBotPluginPreparation plugins = configuration.plugins;
        if (!plugins.hasMissingLibraries()) {
            return false;
        }

        // 根据生效的网络超时设置下载缺少的依赖
        StarBotCoreProperties.Network network = new StarBotCoreProperties.Network();
        Integer connectTimeout = configService.get("starbot.core.network.connect-timeout", Integer.class);
        Integer readTimeout = configService.get("starbot.core.network.read-timeout", Integer.class);
        if (connectTimeout != null) {
            network.setConnectTimeout(connectTimeout);
        }
        if (readTimeout != null) {
            network.setReadTimeout(readTimeout);
        }
        int connectionMillis;
        int readMillis;
        try {
            binder.bind("starbot.core.network", Bindable.ofInstance(network));
            connectionMillis = Math.toIntExact(network.getConnectTimeout() * 1000L);
            readMillis = Math.toIntExact(network.getReadTimeout() * 1000L);
        } catch (BindException | ArithmeticException e) {
            configuration.repairReasons.add("无效的依赖下载参数");
            return false;
        }
        if (connectionMillis < 0 || readMillis < 0) {
            configuration.repairReasons.add("无效的依赖下载参数");
            return false;
        }
        plugins.downloadAndReassemble(mavenBaseUrls, connectionMillis, readMillis);
        return true;
    }

    /**
     * 根据插件配置停用状态更新配置服务
     * @param configuration 启动配置
     */
    private static void refreshConfigurationIfPluginsChanged(StartupConfiguration configuration) throws IOException {
        ConfigService previous = configuration.configService;
        Map<Path, String> disabled = configuration.plugins.getDisabledConfigurations();
        if (previous.getRegistry().getDisabledPlugins().equals(disabled)) {
            return;
        }

        configuration.configService = createConfigService(previous.getPath(), createConfigRegistry(configuration.plugins, disabled), false);
        if (previous.isPasswordReset()) {
            configuration.configService.setPasswordReset(true);
        }
        previous.destroy();
    }

    /**
     * 根据配置校验结果决定启动模式
     * @param configuration 启动配置
     * @param configurationRequested 是否显式启动独立配置中心
     * @param configEnabled 是否启用配置中心
     * @return 启动模式
     */
    private static StartupMode resolveStartupMode(StartupConfiguration configuration, boolean configurationRequested, boolean configEnabled) {
        configuration.configService.getStartupDuplicates().forEach(duplicate -> log.error(duplicate.message()));
        if (configuration.requiresRepair()) {
            List<String> reasons = configuration.repairReasons;
            int last = reasons.size() - 1;
            String reason = last == 0 ? reasons.get(0) : String.join("、", reasons.subList(0, last)) + "和" + reasons.get(last);
            if (configuration.configService.getStartupFormatError() == null) {
                reason = "存在" + reason;
            }

            // 配置中心关闭时提示手动处理，否则进入独立配置中心
            if (!configEnabled) {
                String action = "请修正 data/config.json 后重启 StarBot";
                if (configuration.configService.getRegistry().hasConfigurationClassConflicts()) {
                    action = reasons.size() == 1 ? "请移除对应插件后重启 StarBot" : "请修正 data/config.json 并移除对应插件后重启 StarBot";
                }
                log.error("{}，且配置中心已关闭，{}", reason, action);
                return StartupMode.EXIT;
            }
            if (!configurationRequested) {
                log.error("{}，已切换至独立配置中心模式启动，请处理后重启 StarBot", reason);
                return StartupMode.REPAIR;
            }
        }
        if (!configurationRequested) {
            return StartupMode.NORMAL;
        }
        if (!configEnabled) {
            log.error("配置中心已关闭，无法使用 --config，请在 data/config.json 中将 starbot.core.config-center.enabled 改为 true 后重试");
            return StartupMode.EXIT;
        }
        return StartupMode.CONFIGURATION;
    }

    /**
     * 启动 Spring 容器和终端命令服务
     * @param args 启动参数
     * @param configService 配置管理服务
     * @param plugins StarBot 插件加载准备
     * @param configEnabled 是否启用配置中心
     */
    private static void startNormalApplication(String[] args, ConfigService configService, StarBotPluginPreparation plugins, boolean configEnabled) {
        // 创建 Spring 应用并注册启动监听器
        ClassLoader pluginClassLoader = plugins.getClassLoader();
        StarBotShutdown shutdown = new StarBotShutdown();
        SpringApplication application = new SpringApplication(StarBotCoreApplication.class);
        disableSpringConfigFiles(application);
        if (StarBotBanner.isPrinted()) {
            application.setBannerMode(Banner.Mode.OFF);
        }
        application.setRegisterShutdownHook(false);
        application.setDefaultProperties(configService.getSpringProperties());
        application.addListeners(GenericApplicationListener.forEventType(ApplicationReadyEvent.class, event -> StarBotConsole.open(event.getApplicationContext(), shutdown)));
        application.addInitializers(context -> {
            // 设置启动线程和 Spring 容器使用的插件类加载器
            Thread.currentThread().setContextClassLoader(pluginClassLoader);
            GenericApplicationContext applicationContext = (GenericApplicationContext) context;
            applicationContext.setClassLoader(pluginClassLoader);

            // 初始化生效的 Spring 属性并注册运行时服务
            configService.initializeSpring(context.getEnvironment());
            applicationContext.registerBean("starBotPluginPreparation", StarBotPluginPreparation.class, () -> plugins, definition -> definition.setDestroyMethodName("close"));
            applicationContext.registerBean("starBotShutdown", StarBotShutdown.class, () -> shutdown);
            applicationContext.registerBean("configService", ConfigService.class, () -> configService);
            applicationContext.registerBean("configGetterPostProcessor", ConfigGetterPostProcessor.class, () -> new ConfigGetterPostProcessor(configService));
            applicationContext.registerBean("configMetaRegistry", ConfigMetaRegistry.class, configService::getRegistry);

            // 启用配置中心时注册网页接口，并将 Bean 工厂传给动作服务
            if (configEnabled) {
                applicationContext.registerBean("configWebEndpoint", ConfigWebEndpoint.class, () -> ConfigWebEndpoint.create(configService, applicationContext.getBeanFactory(), pluginClassLoader));
            }
            shutdown.attach(context);
        });

        application.run(args);
    }

    /**
     * 禁用 Spring Boot 配置文件加载，保留其他环境处理器
     * @param application Spring 应用
     */
    private static void disableSpringConfigFiles(SpringApplication application) {
        EnvironmentPostProcessorsFactory factory = EnvironmentPostProcessorsFactory.fromSpringFactories(application.getClassLoader());
        List<ApplicationListener<?>> listeners = new ArrayList<>(application.getListeners());
        listeners.removeIf(EnvironmentPostProcessorApplicationListener.class::isInstance);
        listeners.add(EnvironmentPostProcessorApplicationListener.with((logs, context) -> factory.getEnvironmentPostProcessors(logs, context)
                .stream().filter(processor -> !(processor instanceof ConfigDataEnvironmentPostProcessor)).collect(Collectors.toCollection(ArrayList::new))));
        application.setListeners(listeners);
    }

    /**
     * 关闭插件类加载器
     * @param plugins StarBot 插件加载准备
     */
    private static void closePlugins(StarBotPluginPreparation plugins) {
        try {
            plugins.close();
        } catch (IOException e) {
            log.warn("关闭插件类加载器失败", e);
        }
    }
}
