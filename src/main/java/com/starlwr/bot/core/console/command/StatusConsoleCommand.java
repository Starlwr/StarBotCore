package com.starlwr.bot.core.console.command;

import com.starlwr.bot.core.bootstrap.StarBotBanner;
import com.starlwr.bot.core.console.ConsoleCommandContext;
import com.starlwr.bot.core.plugin.StarBotPluginLoader;
import org.jline.utils.AttributedString;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.StringJoiner;

/**
 * 终端运行状态命令
 */
@Component
public class StatusConsoleCommand implements StarBotConsoleCommand {
    /**
     * StarBot 插件加载器
     */
    private final StarBotPluginLoader pluginLoader;

    @Autowired
    public StatusConsoleCommand(StarBotPluginLoader pluginLoader) {
        this.pluginLoader = pluginLoader;
    }

    @Override
    public String getId() {
        return "starbot.console.status";
    }

    @Override
    public String getName() {
        return "status";
    }

    @Override
    public String getDescription() {
        return "查看 StarBot 运行状态";
    }

    @Override
    public int getArgumentCount() {
        return 0;
    }

    @Override
    public void execute(ConsoleCommandContext context) {
        Duration uptime = Duration.ofMillis(ManagementFactory.getRuntimeMXBean().getUptime());
        String status = "已运行 " + formatUptime(uptime) + " / 已加载 " + pluginLoader.getPlugins().size() + " 个插件";
        String banner = StarBotBanner.getBanner();
        if (banner.isEmpty()) {
            context.reply(status);
            return;
        }

        int bannerWidth = banner.lines().map(AttributedString::fromAnsi).mapToInt(AttributedString::columnLength).max().orElse(0);
        int statusWidth = new AttributedString(status).columnLength();
        int padding = Math.max(0, (bannerWidth - statusWidth) / 2);
        context.reply(banner + "\n\n" + " ".repeat(padding) + status);
    }

    /**
     * 格式化运行时间，省略值为零的时间单位
     * @param uptime 运行时间
     * @return 运行时间文本
     */
    private String formatUptime(Duration uptime) {
        StringJoiner time = new StringJoiner(" ");
        if (uptime.toDays() > 0) {
            time.add(uptime.toDays() + " 天");
        }
        if (uptime.toHoursPart() > 0) {
            time.add(uptime.toHoursPart() + " 时");
        }
        if (uptime.toMinutesPart() > 0) {
            time.add(uptime.toMinutesPart() + " 分");
        }
        if (uptime.toSecondsPart() > 0) {
            time.add(uptime.toSecondsPart() + " 秒");
        }
        return time.setEmptyValue("不足 1 秒").toString();
    }
}
