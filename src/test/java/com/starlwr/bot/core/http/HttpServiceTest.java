package com.starlwr.bot.core.http;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.config.ConfigGetterPostProcessor;
import com.starlwr.bot.core.config.ConfigService;
import com.starlwr.bot.core.config.SpringPropertyBridge;
import com.starlwr.bot.core.config.StarBotCoreProperties;
import com.starlwr.bot.core.config.service.ConfigEditService;
import com.starlwr.bot.core.config.service.ConfigMetaRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * HTTP 请求服务测试
 */
class HttpServiceTest {
    /**
     * 网络日志记录器
     */
    private final Logger logger = (Logger) LoggerFactory.getLogger("NetworkLogger");

    /**
     * 网络日志收集器
     */
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    /**
     * HTTP 客户端
     */
    private final RestTemplate restTemplate = new RestTemplate();

    /**
     * 模拟 HTTP 服务端
     */
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();

    /**
     * 临时配置目录
     */
    @TempDir
    Path directory;

    /**
     * 开始收集网络日志
     */
    @BeforeEach
    void addAppender() {
        appender.start();
        logger.addAppender(appender);
    }

    /**
     * 停止收集网络日志
     */
    @AfterEach
    void removeAppender() {
        logger.detachAppender(appender);
        appender.stop();
    }

    /**
     * 验证响应正文记录的开关和 URL 过滤器在运行期间生效
     */
    @Test
    void appliesResponseLoggingSettingsWithoutRestart() throws Exception {
        // 准备两个接口的模拟响应和配置文件
        String liveUrl = "https://example.com/get_status_info_by_uids?uids=123";
        String otherUrl = "https://example.com/other";
        String liveBody = "{\"code\":0,\"data\":null}";
        server.expect(manyTimes(), requestTo(liveUrl)).andRespond(withSuccess(liveBody, MediaType.APPLICATION_JSON));
        server.expect(manyTimes(), requestTo(otherUrl)).andRespond(withSuccess("other body", MediaType.TEXT_PLAIN));
        Path path = directory.resolve("config.json");
        ConfigMetaRegistry registry = new ConfigMetaRegistry(directory.resolve("plugins"));
        SpringPropertyBridge bridge = new SpringPropertyBridge(registry);
        ConfigService config = new ConfigService(path, registry, bridge, false);
        try {
            // 验证默认只记录请求摘要
            StarBotCoreProperties properties = (StarBotCoreProperties) new ConfigGetterPostProcessor(config)
                    .postProcessAfterInitialization(new StarBotCoreProperties(), "starBotCoreProperties");
            assertThat(properties).isNotNull();
            HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restTemplate, properties);
            assertThat(http.get(liveUrl)).isEqualTo(liveBody);
            assertThat(lastLog().getFormattedMessage()).contains("[200]").doesNotContain(liveBody);

            // 开启正文记录，验证空过滤器列表匹配两个接口
            ConfigEditService editService = new ConfigEditService(config, bridge);
            editService.save(JSONObject.of("raw", """
                    {"starbot":{"core":{"debug":{"network-response-debug":true}}}}
                    """));
            http.get(liveUrl);
            assertThat(lastLog().getFormattedMessage()).contains(liveBody);
            http.get(otherUrl);
            assertThat(lastLog().getFormattedMessage()).contains("other body");

            // 保存过滤器，验证只有匹配的接口会记录正文
            editService.save(JSONObject.of("raw", """
                    {"starbot":{"core":{"debug":{"network-response-debug":true,"network-response-filters":["missing","get_status_info_by_uids"]}}}}
                    """));
            assertThat(config.hasPendingChanges()).isFalse();
            http.get(liveUrl);
            assertThat(lastLog().getFormattedMessage()).contains(liveBody);
            http.get(otherUrl);
            assertThat(lastLog().getFormattedMessage()).contains("[200]").doesNotContain("other body");

            // 清空过滤器，验证原先未匹配的接口恢复记录正文
            config.set("starbot.core.debug.network-response-filters", List.of());
            http.get(otherUrl);
            assertThat(lastLog().getFormattedMessage()).contains("other body");

            // 直接修改配置文件，验证服务重载后停止记录正文
            config.startWatching();
            Files.writeString(path, """
                    {"starbot":{"core":{"debug":{"network-response-debug":false,"network-response-filters":["other"]}}}}
                    """);
            await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> {
                assertThat(properties.getDebug().isNetworkResponseDebug()).isFalse();
                assertThat(properties.getDebug().getNetworkResponseFilters()).containsExactly("other");
            });
            http.get(otherUrl);
            assertThat(lastLog().getFormattedMessage()).doesNotContain("other body");
        } finally {
            config.destroy();
        }
    }

    /**
     * 验证 HTTP 错误会写入异常日志并传给调用方
     */
    @Test
    void logsAndPropagatesHttpErrors() {
        // 模拟带正文的 HTTP 错误响应
        String url = "https://example.com/live";
        String body = "error response body";
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.BAD_REQUEST).body(body));
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restTemplate, new StarBotCoreProperties());

        // 校验调用方收到的状态码和响应正文
        assertThatThrownBy(() -> http.get(url)).isInstanceOfSatisfying(RestClientResponseException.class, exception -> {
            assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(exception.getResponseBodyAsString()).isEqualTo(body);

            // 校验错误日志的级别、请求信息和异常
            ILoggingEvent error = lastLog();
            assertThat(error.getLevel()).isEqualTo(Level.ERROR);
            assertThat(error.getFormattedMessage()).startsWith("GET <- [").contains(exception.getMessage()).endsWith(url);
            assertThat(error.getThrowableProxy()).isNotNull();
            assertThat(error.getThrowableProxy().getClassName()).isEqualTo(exception.getClass().getName());
        });
    }

    /**
     * 获取最近一条网络日志
     * @return 最近一条网络日志
     */
    private ILoggingEvent lastLog() {
        return appender.list.get(appender.list.size() - 1);
    }
}
