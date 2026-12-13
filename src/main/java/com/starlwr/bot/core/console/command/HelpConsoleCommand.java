package com.starlwr.bot.core.console.command;

import com.starlwr.bot.core.console.ConsoleCommandContext;
import com.starlwr.bot.core.console.StarBotConsoleCommandRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 帮助终端命令
 */
@Component
public class HelpConsoleCommand implements StarBotConsoleCommand {
    /**
     * 终端命令注册表
     */
    private final StarBotConsoleCommandRegistry registry;

    @Autowired
    public HelpConsoleCommand(StarBotConsoleCommandRegistry registry) {
        this.registry = registry;
    }

    @Override
    public String getId() {
        return "starbot.console.help";
    }

    @Override
    public String getName() {
        return "help";
    }

    @Override
    public List<String> getAliases() {
        return List.of("?");
    }

    @Override
    public String getDescription() {
        return "查看终端命令列表";
    }

    @Override
    public int getArgumentCount() {
        return 0;
    }

    @Override
    public void execute(ConsoleCommandContext context) {
        List<StarBotConsoleCommand> commands = registry.getCommands();
        for (int index = 0; index < commands.size(); index++) {
            StarBotConsoleCommand command = commands.get(index);
            context.reply((index + 1) + ". " + command.getUsage() + "  " + command.getDescription());
        }
    }
}
