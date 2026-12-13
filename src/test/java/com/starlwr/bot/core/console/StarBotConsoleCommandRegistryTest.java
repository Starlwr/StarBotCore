package com.starlwr.bot.core.console;

import com.starlwr.bot.core.console.command.StarBotConsoleCommand;
import com.starlwr.bot.core.console.command.StopConsoleCommand;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 终端命令注册表测试
 */
class StarBotConsoleCommandRegistryTest {
    /**
     * 验证容器统一发现内置和插件命令，并保留同名或同别名的命令
     */
    @Test
    void discoversCommandsWithSharedNamesAndAliases() {
        var sameName = command("lab.console.stop", "stop", "close");
        var sameAlias = command("lab.console.shutdown", "shutdown", "stop");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(StarBotConsoleCommandRegistry.class, StarBotShutdown.class, StopConsoleCommand.class);
            context.registerBean("sameName", StarBotConsoleCommand.class, () -> sameName);
            context.registerBean("sameAlias", StarBotConsoleCommand.class, () -> sameAlias);
            context.refresh();

            var registry = context.getBean(StarBotConsoleCommandRegistry.class);
            var stop = context.getBean(StopConsoleCommand.class);
            assertEquals(Set.of(stop, sameName, sameAlias), Set.copyOf(registry.find("/STOP")));
            assertEquals(List.of(sameName), registry.find("close"));
        }
    }

    /**
     * 验证重复 ID 只注册一次
     */
    @Test
    void registersUniqueIds() {
        var first = command("lab.console.status", "status");
        var duplicateId = command("lab.console.status", "duplicate");
        var other = command("lab.console.other", "about");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(StarBotConsoleCommandRegistry.class);
            context.registerBean("firstCommand", StarBotConsoleCommand.class, () -> first);
            context.registerBean("duplicateCommand", StarBotConsoleCommand.class, () -> duplicateId);
            context.registerBean("otherCommand", StarBotConsoleCommand.class, () -> other);
            context.refresh();

            var registry = context.getBean(StarBotConsoleCommandRegistry.class);
            assertEquals(List.of(first, other), registry.getCommands());
            assertEquals(List.of(first), registry.find("status"));
            assertEquals(List.of(other), registry.find("about"));
            assertEquals(List.of(), registry.find("duplicate"));
        }
    }

    /**
     * 创建指定 ID、名称与别名的测试命令
     * @param id 命令 ID
     * @param name 命令名称
     * @param aliases 命令别名
     * @return 测试命令
     */
    private static StarBotConsoleCommand command(String id, String name, String... aliases) {
        var command = mock(StarBotConsoleCommand.class);
        when(command.getId()).thenReturn(id);
        when(command.getName()).thenReturn(name);
        when(command.getAliases()).thenReturn(List.of(aliases));
        return command;
    }
}
