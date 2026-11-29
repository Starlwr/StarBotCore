package com.starlwr.bot.core.http;

import com.starlwr.bot.core.config.StarBotCoreProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.DefaultUriBuilderFactory;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/**
 * RestClient 配置
 */
@Configuration
public class RestClientConfig {
    private final StarBotCoreProperties properties;

    @Autowired
    public RestClientConfig(StarBotCoreProperties properties) {
        this.properties = properties;
    }

    @Bean
    public RestClient restClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.of(properties.getNetwork().getConnectTimeout(), ChronoUnit.SECONDS));
        factory.setReadTimeout(Duration.of(properties.getNetwork().getReadTimeout(), ChronoUnit.SECONDS));

        DefaultUriBuilderFactory uriFactory = new DefaultUriBuilderFactory();
        uriFactory.setEncodingMode(DefaultUriBuilderFactory.EncodingMode.URI_COMPONENT);
        return RestClient.builder().requestFactory(factory).uriBuilderFactory(uriFactory).build();
    }
}
