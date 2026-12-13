package com.starlwr.bot.core.console.command;

import com.starlwr.bot.core.console.ConsoleCommandContext;
import com.starlwr.bot.core.plugin.StarBotComponent;
import org.springframework.aop.support.AopUtils;

import java.util.List;

/**
 * StarBot 终端命令，终端命令均应实现此接口，并使用 {@link StarBotComponent} 注解注册至 Spring 容器中
 */
public interface StarBotConsoleCommand {
    /**
     * 命令唯一标识，默认为实现类的全路径类名
     * @return 命令唯一标识
     */
    default String getId() {
        return AopUtils.getTargetClass(this).getName();
    }

    /**
     * 命令名称
     * @return 命令名称
     */
    String getName();

    /**
     * 命令别名
     * @return 命令别名列表
     */
    default List<String> getAliases() {
        return List.of();
    }

    /**
     * 命令简介
     * @return 命令简介
     */
    String getDescription();

    /**
     * 命令用法说明，默认为命令名称
     * @return 命令用法说明
     */
    default String getUsage() {
        return getName();
    }

    /**
     * 命令所需参数个数，非负数表示必须恰好具有该数量的参数，参数数量不符将不会触发命令，默认 -1 表示不限制，由命令自行处理
     * @return 命令参数个数
     */
    default int getArgumentCount() {
        return -1;
    }

    /**
     * 触发命令后命令执行的方法
     * @param context 命令上下文
     */
    void execute(ConsoleCommandContext context);
}
