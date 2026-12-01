package com.starlwr.bot.core.ai;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * AI 模型工厂
 */
@Component
public class AiChatModelFactory {
    private final Map<String, AiChatModelProvider> providers = new HashMap<>();

    @Autowired
    public AiChatModelFactory(List<AiChatModelProvider> providers) {
        for (AiChatModelProvider candidate : providers) {
            String provider = candidate.getProvider();
            Assert.hasText(provider, "AI 模型的接口协议不能为空: " + candidate.getClass().getName());
            Assert.isTrue(this.providers.putIfAbsent(provider, candidate) == null, "重复的 AI 模型接口协议实现: " + provider);
        }
    }

    /**
     * 根据配置创建模型
     * @param name 配置名称
     * @param config 模型配置
     * @return 模型
     */
    public Optional<ChatModel> create(String name, AiModel config) {
        validate(name, config);
        AiChatModelProvider provider = providers.get(config.getProvider());
        if (provider == null) {
            return Optional.empty();
        }
        return Optional.of(Objects.requireNonNull(provider.create(config), "AI 模型 " + name + " 创建失败"));
    }

    /**
     * 检查模型配置
     * @param name 配置名称
     * @param config 模型配置
     */
    private void validate(String name, AiModel config) {
        int maxTimeoutSeconds = Integer.MAX_VALUE / 1000;

        Assert.hasText(name, "AI 模型配置名称不能为空");
        Assert.notNull(config, "AI 模型 " + name + " 的模型配置不能为空");

        String prefix = "AI 模型 " + name + " 模型配置的 ";
        Assert.hasText(config.getProvider(), prefix + "provider 不能为空");
        Assert.hasText(config.getBaseUrl(), prefix + "base-url 不能为空");
        Assert.hasText(config.getApiKey(), prefix + "api-key 不能为空");
        Assert.hasText(config.getModel(), prefix + "model 不能为空");
        Assert.isTrue(config.getMaxTokens() > 0, prefix + "max-tokens 必须大于 0");
        Assert.isTrue(config.getMaxRetries() >= 0, prefix + "max-retries 不能小于 0");
        Assert.isTrue(config.getStructuredOutputMaxRepeatAttempts() >= 0, prefix + "structured-output-max-repeat-attempts 不能小于 0");
        Assert.isTrue(config.getTimeout() > 0, prefix + "timeout 必须大于 0");
        Assert.isTrue(config.getTimeout() <= maxTimeoutSeconds, prefix + "timeout 不能超过 " + maxTimeoutSeconds + " 秒");

        try {
            URI uri = URI.create(config.getBaseUrl());
            Assert.isTrue(("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null,
                    prefix + "base-url 必须为有效的接口地址");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(prefix + "base-url 必须为有效的接口地址");
        }
    }
}
