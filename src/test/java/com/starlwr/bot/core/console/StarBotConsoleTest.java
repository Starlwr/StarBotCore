package com.starlwr.bot.core.console;

import com.starlwr.bot.core.console.command.HelpConsoleCommand;
import com.starlwr.bot.core.console.command.PluginsConsoleCommand;
import com.starlwr.bot.core.console.command.StarBotConsoleCommand;
import com.starlwr.bot.core.console.command.StatusConsoleCommand;
import com.starlwr.bot.core.plugin.StarBotPluginLoader;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.DumbTerminal;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.ReflectionUtils;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * StarBot 终端命令测试
 */
class StarBotConsoleTest {
    /**
     * 验证仅有一个命令名称匹配时，参数个数错误只显示用法
     */
    @Test
    void showsOnlyUsageWhenSingleCommandHasWrongArgumentCount() throws Exception {
        var registry = mock(StarBotConsoleCommandRegistry.class);
        var summary = command("cache", "查看缓存概况", 0);
        when(registry.find("cache")).thenReturn(List.of(summary));

        assertEquals(List.of("用法：cache"), dispatch(registry, "cache images"));
        verify(summary, never()).execute(any());
    }

    /**
     * 验证同名命令的参数个数均不匹配时，按顺序显示参数个数、用法和简介
     */
    @Test
    void showsNumberedUsagesWhenNoArgumentCountMatches() throws Exception {
        var registry = mock(StarBotConsoleCommandRegistry.class);
        var summary = command("cache", "查看缓存概况", 0);
        var resize = command("cache <名称> <容量>", "调整指定缓存的容量", 2);
        when(registry.find("cache")).thenReturn(List.of(summary, resize));

        assertEquals(List.of(
                "cache 的参数个数不匹配，当前输入了 1 个参数",
                "1. cache  查看缓存概况",
                "2. cache <名称> <容量>  调整指定缓存的容量"
        ), dispatch(registry, "cache \"图片 缓存\""));
        verify(summary, never()).execute(any());
        verify(resize, never()).execute(any());
    }

    /**
     * 验证帮助命令按注册表顺序显示终端命令的编号、用法和简介
     */
    @Test
    void helpShowsNumberedUsagesAndDescriptions() throws Exception {
        var registry = mock(StarBotConsoleCommandRegistry.class);
        var help = new HelpConsoleCommand(registry);
        var resize = command("cache <名称> <容量>", "调整指定缓存的容量", 2);
        when(registry.find("help")).thenReturn(List.of(help));
        when(registry.getCommands()).thenReturn(List.of(help, resize));

        assertEquals(List.of(
                "1. help  查看终端命令列表",
                "2. cache <名称> <容量>  调整指定缓存的容量"
        ), dispatch(registry, "help"));
    }

    /**
     * 验证已加载插件列表为空时的终端提示
     */
    @Test
    void pluginsShowsEmptyLoadedList() throws Exception {
        var registry = mock(StarBotConsoleCommandRegistry.class);
        var plugins = new PluginsConsoleCommand(new StarBotPluginLoader());
        when(registry.find("plugins")).thenReturn(List.of(plugins));

        assertEquals(List.of("暂无已加载插件"), dispatch(registry, "plugins"));
    }

    /**
     * 验证状态命令每次都在 Banner 下方空一行并居中显示运行状态
     */
    @Test
    void statusShowsBannerAndUptime() throws Exception {
        var registry = mock(StarBotConsoleCommandRegistry.class);
        var status = new StatusConsoleCommand(new StarBotPluginLoader());
        when(registry.find("status")).thenReturn(List.of(status));
        for (int i = 0; i < 2; i++) {
            List<String> output = dispatch(registry, "status");
            assertThat(output).anyMatch(line -> line.contains("github.com/Starlwr/StarBot"));
            int statusIndex = output.size() - 1;
            assertThat(output.get(statusIndex - 1)).isEmpty();

            String statusLine = output.get(statusIndex);
            String statusText = statusLine.stripLeading();
            assertThat(statusText).startsWith("已运行 ").endsWith(" / 已加载 0 个插件");
            int bannerWidth = output.subList(0, statusIndex - 1).stream()
                    .map(AttributedString::fromAnsi).mapToInt(AttributedString::columnLength).max().orElseThrow();
            int statusWidth = new AttributedString(statusText).columnLength();
            assertEquals(Math.max(0, (bannerWidth - statusWidth) / 2), statusLine.length() - statusText.length());
        }

        Duration uptime = Duration.ofDays(500).plusHours(1).plusMinutes(3).plusSeconds(42);
        assertEquals("500 天 1 时 3 分 42 秒", ReflectionTestUtils.invokeMethod(status, "formatUptime", uptime));
        assertEquals("1 天 3 分", ReflectionTestUtils.invokeMethod(status, "formatUptime", Duration.ofDays(1).plusMinutes(3)));
        assertEquals("不足 1 秒", ReflectionTestUtils.invokeMethod(status, "formatUptime", Duration.ZERO));
    }

    /**
     * 执行终端命令并收集输出
     * @param registry 终端命令注册表
     * @param line 命令输入
     * @return 终端输出行列表
     */
    private static List<String> dispatch(StarBotConsoleCommandRegistry registry, String line) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var terminal = new DumbTerminal("StarBot", "dumb", InputStream.nullInputStream(), output, StandardCharsets.UTF_8)) {
            var constructor = ReflectionUtils.accessibleConstructor(StarBotConsole.class,
                    Terminal.class, StarBotShutdown.class, StarBotConsoleCommandRegistry.class);
            var console = constructor.newInstance(terminal, new StarBotShutdown(), registry);
            ReflectionTestUtils.invokeMethod(console, "dispatch", line);
        }
        return output.toString(StandardCharsets.UTF_8).lines().toList();
    }

    /**
     * 创建测试命令
     * @param usage 命令用法
     * @param description 命令简介
     * @param argumentCount 命令参数个数
     * @return 测试命令
     */
    private static StarBotConsoleCommand command(String usage, String description, int argumentCount) {
        var command = mock(StarBotConsoleCommand.class);
        when(command.getUsage()).thenReturn(usage);
        when(command.getDescription()).thenReturn(description);
        when(command.getArgumentCount()).thenReturn(argumentCount);
        return command;
    }
}
