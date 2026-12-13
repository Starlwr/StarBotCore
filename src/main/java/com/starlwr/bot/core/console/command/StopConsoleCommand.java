package com.starlwr.bot.core.console.command;

import com.starlwr.bot.core.console.ConsoleCommandContext;
import com.starlwr.bot.core.console.StarBotShutdown;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 终端关闭命令
 */
@Component
public class StopConsoleCommand implements StarBotConsoleCommand {
    /**
     * StarBot 关闭服务
     */
    private final StarBotShutdown shutdown;

    @Autowired
    public StopConsoleCommand(StarBotShutdown shutdown) {
        this.shutdown = shutdown;
    }

    @Override
    public String getId() {
        return "starbot.console.stop";
    }

    @Override
    public String getName() {
        return "stop";
    }

    @Override
    public String getDescription() {
        return "退出 StarBot";
    }

    @Override
    public int getArgumentCount() {
        return 0;
    }

    @Override
    public void execute(ConsoleCommandContext context) {
        shutdown.stop();
    }
}
