package com.starlwr.bot.core.config.web;

import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.config.ConfigService;
import com.starlwr.bot.core.config.SpringPropertyBridge;
import com.starlwr.bot.core.config.service.ConfigMetaRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.util.PlaceholderResolutionException;

import java.io.IOException;
import java.net.BindException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

/**
 * 独立配置中心启动服务
 */
@Slf4j
public class StandaloneConfigCenter {
    /**
     * 配置中心默认端口
     */
    private static final int DEFAULT_PORT = 7827;

    private StandaloneConfigCenter() {
    }

    /**
     * 启动独立配置中心
     * @param args 启动参数
     * @param configService 配置管理服务
     * @param classLoader 配置动作类加载器
     * @param invalidDocument 配置文件是否无效
     * @param errors 配置字段校验错误列表
     * @param closeConfiguration 配置资源的关闭操作
     * @return 是否成功启动服务
     */
    public static boolean start(String[] args, ConfigService configService, ClassLoader classLoader, boolean invalidDocument,
                                List<JSONObject> errors, Runnable closeConfiguration) {
        Thread.currentThread().setContextClassLoader(classLoader);
        ConfigWebEndpoint endpoint = null;
        ConfigServer server = null;
        boolean started = false;
        try {
            // 排除配置文件中无效的监听属性，保留其他启动配置源
            Map<String, Object> properties = configService.getSpringProperties();
            boolean invalidAddress = invalidDocument || hasInvalidListenerProperty(errors, "server.address");
            boolean invalidPort = invalidDocument || hasInvalidListenerProperty(errors, "server.port");
            if (invalidAddress) {
                properties.remove("server.address");
            }
            if (invalidPort) {
                properties.remove("server.port");
            }
            StandardEnvironment environment = SpringPropertyBridge.startupEnvironment(args, properties);

            // 检查监听属性冲突并读取监听地址和端口
            ConfigMetaRegistry registry = configService.getRegistry();
            String host = environment.getProperty("server.address");
            if (host == null && !invalidAddress && registry.hasSelectionConflict(List.of("advanced", "server.address"))) {
                log.error("监听地址存在配置冲突，请在 data/config.json 中设置 server.address 或使用 --server.address 指定");
                return false;
            }
            if (!environment.containsProperty("server.port") && !invalidPort && registry.hasSelectionConflict(List.of("advanced", "server.port"))) {
                log.error("监听端口存在配置冲突，请在 data/config.json 中设置 server.port 或使用 --server.port 指定");
                return false;
            }
            int port = configurationPort(environment, invalidPort);
            String address = host != null ? host : invalidAddress ? "127.0.0.1" : "0.0.0.0";

            // 启动 HTTP 服务和文件监听，成功后接管关闭操作
            if (!invalidDocument && CollectionUtils.isEmpty(errors)) {
                configService.initializeSpring(environment);
            }
            endpoint = ConfigWebEndpoint.create(configService, null, classLoader);
            server = new ConfigServer(address, port, endpoint);
            configService.startWatching();
            server.start();
            endpoint.printAccessInfo(address, server.getPort());
            ConfigServer runningServer = server;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    runningServer.stop();
                } finally {
                    closeConfiguration.run();
                }
            }, "config-shutdown"));
            started = true;
            return true;
        } catch (UnknownHostException e) {
            log.error("无法解析监听地址，请检查 server.address");
        } catch (BindException e) {
            log.error("无法绑定监听端口，请检查 server.port 是否已被占用");
        } catch (PlaceholderResolutionException e) {
            log.error("配置中心启动属性存在无法解析的占位符，请处理后重启 StarBot");
        } catch (ConversionException e) {
            log.error("配置中心启动属性存在类型转换异常，请处理后重启 StarBot");
        } catch (IOException | RuntimeException e) {
            log.error("启动独立配置中心失败", e);
        } finally {
            if (!started) {
                if (server != null) {
                    server.stop();
                } else if (endpoint != null) {
                    endpoint.destroy();
                }
            }
        }
        return false;
    }

    /**
     * 判断监听属性或其上级节点是否存在校验错误
     * @param errors 配置字段校验错误列表
     * @param property Spring 监听属性名
     * @return 监听属性是否无效
     */
    private static boolean hasInvalidListenerProperty(List<JSONObject> errors, String property) {
        List<String> path = List.of("advanced", property);
        return errors.stream().anyMatch(error -> {
            List<?> invalidPath = error.getJSONArray("path");
            return invalidPath.size() <= path.size() && path.subList(0, invalidPath.size()).equals(invalidPath);
        });
    }

    /**
     * 读取配置中心监听端口，无效时使用默认端口
     * @param environment 启动环境
     * @param invalidDocumentPort 配置文件中的端口是否无效
     * @return 监听端口
     */
    private static int configurationPort(StandardEnvironment environment, boolean invalidDocumentPort) {
        try {
            Integer port = environment.getProperty("server.port", Integer.class);
            if (port == null && !invalidDocumentPort) {
                return DEFAULT_PORT;
            }
            if (port != null && port >= 0 && port <= 65535) {
                return port;
            }
        } catch (ConversionException | PlaceholderResolutionException ignored) {
        }
        log.warn("无效的监听端口，已自动切换至 {}", DEFAULT_PORT);
        environment.getPropertySources().addFirst(new MapPropertySource("configPortFallback", Map.of("server.port", DEFAULT_PORT)));
        return DEFAULT_PORT;
    }
}
