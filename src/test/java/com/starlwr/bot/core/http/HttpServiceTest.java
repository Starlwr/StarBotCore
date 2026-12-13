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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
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
     * HTTP 客户端构建器
     */
    private final RestClient.Builder clientBuilder = new RestClientConfig(new StarBotCoreProperties()).restClient().mutate();

    /**
     * 模拟 HTTP 服务端
     */
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).ignoreExpectOrder(true).build();

    /**
     * HTTP 客户端
     */
    private final RestClient restClient = clientBuilder.build();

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
        ConfigMetaRegistry registry = new ConfigMetaRegistry(List.of(), Map.of(), Map.of());
        SpringPropertyBridge bridge = new SpringPropertyBridge(registry);
        ConfigService config = new ConfigService(path, registry, bridge, false);
        try {
            // 验证默认只记录请求摘要
            StarBotCoreProperties properties = (StarBotCoreProperties) new ConfigGetterPostProcessor(config)
                    .postProcessAfterInitialization(new StarBotCoreProperties(), "starBotCoreProperties");
            assertThat(properties).isNotNull();
            HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, properties);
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
     * 验证字符串 URL 的编码、指定的请求头和多条响应 Cookie
     */
    @Test
    void preservesEncodedUrlAndResponseCookies() {
        String url = "https://example.com/login?keyword=中文+测试&token=%2F";
        server.expect(requestTo("https://example.com/login?keyword=%E4%B8%AD%E6%96%87+%E6%B5%8B%E8%AF%95&token=%252F"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(headerDoesNotExist(HttpHeaders.CONTENT_LENGTH))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(header(HttpHeaders.COOKIE, "session=old"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.SET_COOKIE, "session=new; Path=/", "uid=123; Path=/"));
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, new StarBotCoreProperties());

        var response = http.getForEntity(url, Map.of(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE, HttpHeaders.COOKIE, "session=old"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE)).containsExactly("session=new; Path=/", "uid=123; Path=/");
        assertThat(response.getBody()).isEqualTo("{}");
        server.verify();
    }

    /**
     * 验证 JSON、表单和无正文的 POST 请求
     */
    @Test
    void preservesJsonFormAndEmptyPostBodies() {
        // 设置不同正文类型对应的请求头和正文预期
        String jsonUrl = "https://example.com/json";
        String formUrl = "https://example.com/form";
        String emptyUrl = "https://example.com/empty";
        server.expect(requestTo(jsonUrl)).andExpect(method(HttpMethod.POST))
                .andExpect(request -> assertThat(request.getHeaders().getAccept()).containsExactly(
                        MediaType.TEXT_PLAIN, MediaType.APPLICATION_JSON, new MediaType("application", "*+json"), MediaType.ALL))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"key\":\"value\"}"))
                .andRespond(withSuccess("json", MediaType.TEXT_PLAIN));
        server.expect(requestTo(formUrl)).andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string("keyword=%E4%B8%AD+%E6%96%87%2BA"))
                .andRespond(withSuccess("form", MediaType.TEXT_PLAIN));
        server.expect(requestTo(emptyUrl)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.CONTENT_LENGTH, "0"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().string(""))
                .andRespond(withNoContent());
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, new StarBotCoreProperties());

        // 发起三类 POST 请求并校验返回结果
        assertThat(http.post(jsonUrl, Map.of(), Map.of("key", "value"))).isEqualTo("json");
        assertThat(http.postAsForm(formUrl, Map.of(), Map.of("keyword", "中 文+A"))).isEqualTo("form");
        var response = http.postForEntity(emptyUrl, Map.of(), null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(response.getBody()).isNull();
        server.verify();
    }

    /**
     * 验证无正文的 POST 原样保留调用方指定的 Content-Length
     */
    @Test
    void preservesExplicitContentLengthOnEmptyPost() {
        String url = "https://example.com/empty";
        server.expect(requestTo(url)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.CONTENT_LENGTH, "00"))
                .andRespond(withNoContent());
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, new StarBotCoreProperties());

        assertThat(http.postForEntity(url, Map.of(HttpHeaders.CONTENT_LENGTH, "00"), null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        server.verify();
    }

    /**
     * 验证二进制请求的默认 Accept 请求头和返回字节
     */
    @Test
    void preservesBinaryResponseAndAcceptHeader() {
        String url = "https://example.com/plugin.jar";
        byte[] body = {0, 1, -1};
        server.expect(requestTo(url)).andExpect(method(HttpMethod.GET))
                .andExpect(request -> assertThat(request.getHeaders().getAccept()).containsExactly(
                        MediaType.APPLICATION_OCTET_STREAM, MediaType.APPLICATION_JSON, new MediaType("application", "*+json"), MediaType.ALL))
                .andRespond(withSuccess(body, MediaType.APPLICATION_OCTET_STREAM));
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, new StarBotCoreProperties());

        assertThat(http.getBytes(url)).isEqualTo(body);
        server.verify();
    }

    /**
     * 验证 HTTP 错误会写入异常日志并传给调用方
     */
    @Test
    void logsAndPropagatesHttpErrors() {
        // 模拟带正文的 HTTP 错误响应
        String url = "https://example.com/live";
        String body = "error response body";
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.FORBIDDEN).body(body).header("X-Request-Id", "request-1"));
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, new StarBotCoreProperties());

        // 校验调用方收到的状态码和响应正文
        assertThatThrownBy(() -> http.get(url)).isInstanceOfSatisfying(HttpClientErrorException.Forbidden.class, exception -> {
            assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            HttpHeaders headers = Objects.requireNonNull(exception.getResponseHeaders());
            assertThat(headers.getOrEmpty("X-Request-Id")).first().isEqualTo("request-1");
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
     * 验证读取超时异常的原始原因可供调用方判断是否重试
     */
    @Test
    void preservesSocketTimeoutCause() {
        String url = "https://example.com/slow";
        SocketTimeoutException timeout = new SocketTimeoutException("Read timed out");
        server.expect(requestTo(url)).andRespond(withException(timeout));
        HttpService http = new HttpService(new ThreadPoolTaskExecutor(), restClient, new StarBotCoreProperties());

        assertThatThrownBy(() -> http.get(url)).isInstanceOf(ResourceAccessException.class).hasCause(timeout);
        server.verify();
    }

    /**
     * 获取最近一条网络日志
     * @return 最近一条网络日志
     */
    private ILoggingEvent lastLog() {
        return appender.list.get(appender.list.size() - 1);
    }
}
