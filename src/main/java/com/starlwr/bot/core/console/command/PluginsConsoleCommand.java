package com.starlwr.bot.core.console.command;

import com.starlwr.bot.core.console.ConsoleCommandContext;
import com.starlwr.bot.core.plugin.StarBotPlugin;
import com.starlwr.bot.core.plugin.StarBotPluginLoader;
import com.starlwr.bot.core.plugin.StarBotPluginMeta;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 插件列表终端命令
 */
@Component
public class PluginsConsoleCommand implements StarBotConsoleCommand {
    /**
     * StarBot 插件加载器
     */
    private final StarBotPluginLoader pluginLoader;

    @Autowired
    public PluginsConsoleCommand(StarBotPluginLoader pluginLoader) {
        this.pluginLoader = pluginLoader;
    }

    @Override
    public String getId() {
        return "starbot.console.plugins";
    }

    @Override
    public String getName() {
        return "plugins";
    }

    @Override
    public String getDescription() {
        return "查看已加载插件列表";
    }

    @Override
    public int getArgumentCount() {
        return 0;
    }

    @Override
    public void execute(ConsoleCommandContext context) {
        List<StarBotPlugin> plugins = pluginLoader.getPlugins();
        if (CollectionUtils.isEmpty(plugins)) {
            context.reply("暂无已加载插件");
            return;
        }

        for (int index = 0; index < plugins.size(); index++) {
            StarBotPluginMeta meta = plugins.get(index).getMeta();
            context.reply("%d. %s v%s --%s：%s".formatted(index + 1, meta.getName(), meta.getVersion(), meta.getAuthor(), meta.getDescription()));
        }
    }
}
