package com.starlwr.bot.core.ai;

import com.starlwr.bot.core.config.StarBotCoreProperties;
import com.starlwr.bot.core.config.StarBotCoreThreadPoolConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AI 服务测试
 */
class StarBotAiServiceTest {
    private static final String OPENAI = "OpenAI";

    private static final String ANTHROPIC = "Anthropic";

    @Configuration(proxyBeanMethods = false)
    @Import({StarBotCoreThreadPoolConfig.class, AiChatModelFactory.class, StarBotAiService.class})
    static class TestConfig {
        /**
         * 根据测试环境绑定 Core 配置
         * @param environment 测试环境
         * @return Core 配置
         */
        @Bean
        StarBotCoreProperties properties(Environment environment) {
            return Binder.get(environment).bindOrCreate("starbot.core", StarBotCoreProperties.class);
        }

        /**
         * 创建注入 AI 服务的测试插件组件
         * @param service AI 服务
         * @return 测试插件组件
         */
        @Bean
        PluginClient pluginClient(StarBotAiService service) {
            return new PluginClient(service);
        }
    }

    private record PluginClient(StarBotAiService aiService) {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    /**
     * 未配置模型的既有部署仍能正常创建服务，插件可以注入同一个 StarBotAiService
     */
    @Test
    void startsWithoutModelsAndInjectsServiceIntoPlugins() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(StarBotAiService.class);
            StarBotAiService service = context.getBean(StarBotAiService.class);
            assertThat(service.getModelNames()).isEmpty();
            assertThatThrownBy(() -> service.chat("你好")).isInstanceOf(IllegalStateException.class)
                    .hasMessage("AI 服务不可用，请先在 starbot.core.ai.models 中配置模型");
            assertThat(context.getBean(StarBotCoreProperties.class).getAi().getDefaultModel()).isNull();
            assertThat(context.getBean(StarBotCoreProperties.class).getAiThread().getQueueCapacity()).isEqualTo(10);
            assertThat(new AiModel().getStructuredOutputMaxRepeatAttempts()).isEqualTo(3);
            assertThat(context.getBean(PluginClient.class).aiService()).isSameAs(service);
        });
    }

    /**
     * 验证只有一个模型时无需配置 default-model，默认调用自动选择该模型
     */
    @Test
    void startsWithSingleModelWithoutDefaultModel() {
        runner.withBean(AiChatModelProvider.class, () -> testProvider(OPENAI)).withPropertyValues(
                "starbot.core.ai.models.local.provider=OpenAI",
                "starbot.core.ai.models.local.base-url=http://127.0.0.1",
                "starbot.core.ai.models.local.api-key=local-key",
                "starbot.core.ai.models.local.model=test-model"
        ).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(StarBotCoreProperties.class).getAi().getDefaultModel()).isNull();
            StarBotAiService service = context.getBean(StarBotAiService.class);
            assertThat(service.getChatClient()).isSameAs(service.getChatClient("local"));
        });
    }

    /**
     * 验证配置多个模型时必须手动指定 default-model，不自动选择其中一个
     * @param defaultModel 默认模型配置值
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void rejectsMultipleModelsWithoutDefaultModel(String defaultModel) {
        ApplicationContextRunner configuredRunner = runner.withPropertyValues(
                "starbot.core.ai.models.first.provider=OpenAI",
                "starbot.core.ai.models.first.base-url=http://127.0.0.1",
                "starbot.core.ai.models.first.api-key=local-key",
                "starbot.core.ai.models.first.model=first-model",
                "starbot.core.ai.models.second.provider=OpenAI",
                "starbot.core.ai.models.second.base-url=http://127.0.0.1",
                "starbot.core.ai.models.second.api-key=local-key",
                "starbot.core.ai.models.second.model=second-model"
        );
        if (defaultModel != null) {
            configuredRunner = configuredRunner.withPropertyValues("starbot.core.ai.default-model=" + defaultModel);
        }
        configuredRunner.run(context -> assertThat(context).hasFailed().getFailure()
                .hasRootCauseMessage("配置多个 AI 模型时必须指定默认模型 default-model"));
    }

    /**
     * 验证两种协议均要求手动配置 base-url，未配置或仅包含空白时在启动阶段报错
     * @param provider 接口协议
     * @param baseUrl 接口地址配置值
     */
    @ParameterizedTest
    @MethodSource("missingAndBlankBaseUrls")
    void rejectsMissingOrBlankBaseUrl(String provider, String baseUrl) {
        ApplicationContextRunner configuredRunner = runner.withPropertyValues(
                "starbot.core.ai.models.local.provider=" + provider,
                "starbot.core.ai.models.local.api-key=local-key",
                "starbot.core.ai.models.local.model=test-model"
        );
        if (baseUrl != null) {
            configuredRunner = configuredRunner.withPropertyValues("starbot.core.ai.models.local.base-url=" + baseUrl);
        }
        configuredRunner.run(context -> assertThat(context).hasFailed().getFailure()
                .hasRootCauseMessage("AI 模型 local 模型配置的 base-url 不能为空"));
    }

    /**
     * 验证多模型、环境变量占位符、超时、结构化修复和独立线程池参数均可通过配置绑定
     */
    @Test
    void bindsNamedModelsAndThreadPool() {
        runner.withPropertyValues(
                "test.ai.key=local-key",
                "starbot.core.ai.default-model=local",
                "starbot.core.ai.models.local.provider=OpenAI",
                "starbot.core.ai.models.local.base-url=https://api.deepseek.com",
                "starbot.core.ai.models.local.api-key=${test.ai.key}",
                "starbot.core.ai.models.local.model=deepseek-flash",
                "starbot.core.ai.models.local.timeout=7",
                "starbot.core.ai.models.local.structured-output-max-repeat-attempts=2",
                "starbot.core.ai.models.local.extra-body.thinking.type=disabled",
                "starbot.core.ai-thread.core-pool-size=1",
                "starbot.core.ai-thread.max-pool-size=3",
                "starbot.core.ai-thread.queue-capacity=5"
        ).run(context -> {
            assertThat(context).hasNotFailed();
            StarBotCoreProperties properties = context.getBean(StarBotCoreProperties.class);
            AiModel model = properties.getAi().getModels().get("local");
            assertThat(model.getApiKey()).isEqualTo("local-key");
            assertThat(model.getTimeout()).isEqualTo(7);
            assertThat(model.getStructuredOutputMaxRepeatAttempts()).isEqualTo(2);
            assertThat(model.getProvider()).isEqualTo(OPENAI);
            assertThat(model.getExtraBody()).containsEntry("thinking", Map.of("type", "disabled"));
            assertThat(properties.getAiThread().getQueueCapacity()).isEqualTo(5);
            ThreadPoolTaskExecutor executor = context.getBean("aiThreadPool", ThreadPoolTaskExecutor.class);
            assertThat(executor.getCorePoolSize()).isEqualTo(1);
            assertThat(executor.getMaxPoolSize()).isEqualTo(3);
            assertThat(context.getBean(StarBotAiService.class).getModelNames()).containsExactly("local");
        });
    }

    /**
     * 验证启用模型缺少密钥时在启动阶段明确报错
     */
    @Test
    void rejectsMissingCredentialsWhenEnabled() {
        runner.withPropertyValues(
                "starbot.core.ai.default-model=local",
                "starbot.core.ai.models.local.provider=OpenAI",
                "starbot.core.ai.models.local.base-url=http://127.0.0.1",
                "starbot.core.ai.models.local.model=test-model"
        ).run(context -> assertThat(context).hasFailed()
                .getFailure().hasRootCauseMessage("AI 模型 local 模型配置的 api-key 不能为空"));
    }

    /**
     * 验证结构化自动修复次数不能配置为负数
     */
    @Test
    void rejectsNegativeStructuredRepairAttempts() {
        runner.withPropertyValues(
                "starbot.core.ai.default-model=local",
                "starbot.core.ai.models.local.provider=OpenAI",
                "starbot.core.ai.models.local.base-url=http://127.0.0.1",
                "starbot.core.ai.models.local.api-key=local-key",
                "starbot.core.ai.models.local.model=test-model",
                "starbot.core.ai.models.local.structured-output-max-repeat-attempts=-1"
        ).run(context -> assertThat(context).hasFailed().getFailure()
                .hasRootCauseMessage("AI 模型 local 模型配置的 structured-output-max-repeat-attempts 不能小于 0"));
    }

    /**
     * 验证已配置模型时 default-model 必须指向其中一个配置
     */
    @Test
    void rejectsMissingDefaultModel() {
        runner.withPropertyValues(
                        "starbot.core.ai.default-model=missing",
                        "starbot.core.ai.models.local.provider=OpenAI",
                        "starbot.core.ai.models.local.base-url=http://127.0.0.1",
                        "starbot.core.ai.models.local.api-key=local-key",
                        "starbot.core.ai.models.local.model=test-model")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasRootCauseMessage("默认 AI 模型 default-model 必须为已配置的模型"));
    }

    /**
     * 验证已配置的模型独立判断可用性，并按照指定的默认模型路由
     * @param openAiInstalled 是否安装 OpenAI 协议插件
     * @param anthropicInstalled 是否安装 Anthropic 协议插件
     */
    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void discoversInstalledProviders(boolean openAiInstalled, boolean anthropicInstalled) {
        ApplicationContextRunner configuredRunner = runner.withPropertyValues(
                "starbot.core.ai.default-model=anthropic",
                "starbot.core.ai.models.openai.provider=OpenAI",
                "starbot.core.ai.models.openai.base-url=http://127.0.0.1",
                "starbot.core.ai.models.openai.api-key=local-key",
                "starbot.core.ai.models.openai.model=openai-model",
                "starbot.core.ai.models.anthropic.provider=Anthropic",
                "starbot.core.ai.models.anthropic.base-url=http://127.0.0.1",
                "starbot.core.ai.models.anthropic.api-key=local-key",
                "starbot.core.ai.models.anthropic.model=anthropic-model"
        );
        if (openAiInstalled) {
            configuredRunner = configuredRunner.withBean("openAiProvider", AiChatModelProvider.class, () -> testProvider(OPENAI));
        }
        if (anthropicInstalled) {
            configuredRunner = configuredRunner.withBean("anthropicProvider", AiChatModelProvider.class, () -> testProvider(ANTHROPIC));
        }

        configuredRunner.run(context -> {
            assertThat(context).hasNotFailed();
            StarBotAiService service = context.getBean(StarBotAiService.class);
            assertThat(service.getModelNames()).containsExactlyInAnyOrder("openai", "anthropic");
            assertThat(service.isModelAvailable("openai")).isEqualTo(openAiInstalled);
            assertThat(service.isModelAvailable(null)).isEqualTo(anthropicInstalled);
            assertThat(service.isModelAvailable(" ")).isEqualTo(anthropicInstalled);
            assertThat(service.isModelAvailable("missing")).isFalse();
            assertThatThrownBy(() -> service.chat("missing", new Prompt("你好"))).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("AI 模型配置不存在: missing");

            if (anthropicInstalled) {
                assertThat(service.chat("你好")).isEqualTo("anthropic-model");
            } else {
                assertThatThrownBy(() -> service.chat("你好")).isInstanceOf(IllegalStateException.class)
                        .hasMessage("AI 模型 anthropic 不可用，请安装支持 Anthropic 协议的插件");
                assertThatThrownBy(() -> service.chatAsync(new Prompt("你好")).join())
                        .isInstanceOf(CompletionException.class)
                        .hasCauseInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> service.stream(new Prompt("你好")).blockLast()).isInstanceOf(IllegalStateException.class)
                        .hasMessage("AI 模型 anthropic 不可用，请安装支持 Anthropic 协议的插件");
            }

            if (openAiInstalled) {
                assertThat(service.chat("openai", new Prompt("你好")).getResult().getOutput().getText()).isEqualTo("openai-model");
            } else {
                assertThatThrownBy(() -> service.chat("openai", new Prompt("你好"))).isInstanceOf(IllegalStateException.class)
                        .hasMessage("AI 模型 openai 不可用，请安装支持 OpenAI 协议的插件");
            }
        });
    }

    /**
     * 验证一个协议不能有多个提供器
     */
    @Test
    void rejectsDuplicateProviders() {
        runner.withBean("firstProvider", AiChatModelProvider.class, () -> testProvider(OPENAI))
                .withBean("secondProvider", AiChatModelProvider.class, () -> testProvider(OPENAI))
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasRootCauseMessage("重复的 AI 模型接口协议实现: OpenAI"));
    }

    /**
     * 根据插件注册的协议名称创建模型
     */
    @Test
    void discoversCustomProtocol() {
        runner.withBean(AiChatModelProvider.class, () -> testProvider("Custom"))
                .withPropertyValues(
                        "starbot.core.ai.models.local.provider=Custom",
                        "starbot.core.ai.models.local.base-url=http://127.0.0.1",
                        "starbot.core.ai.models.local.api-key=local-key",
                        "starbot.core.ai.models.local.model=custom-model")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    StarBotAiService service = context.getBean(StarBotAiService.class);
                    assertThat(service.chat("你好")).isEqualTo("custom-model");
                });
    }

    /**
     * 创建指定协议的测试模型提供器
     * @param provider 接口协议
     * @return 测试模型提供器
     */
    private static AiChatModelProvider testProvider(String provider) {
        return new AiChatModelProvider() {
            /**
             * 获取测试接口协议
             * @return 接口协议
             */
            @Override
            public String getProvider() {
                return provider;
            }

            /**
             * 创建以服务端模型名称作为回复的测试模型
             * @param config 模型配置
             * @return 测试模型
             */
            @Override
            public ChatModel create(AiModel config) {
                return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(config.getModel()))));
            }
        };
    }

    /**
     * 生成两种协议下缺失、空字符串及空白基础地址的测试参数
     * @return 协议与基础地址的参数组合
     */
    private static Stream<Arguments> missingAndBlankBaseUrls() {
        return Stream.of(OPENAI, ANTHROPIC)
                .flatMap(provider -> Stream.of(null, "", " \t ").map(baseUrl -> Arguments.of(provider, baseUrl)));
    }
}
