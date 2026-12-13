package com.starlwr.bot.core.console;

import lombok.Getter;

import java.util.List;
import java.util.function.Consumer;

/**
 * StarBot 终端命令上下文
 */
public class ConsoleCommandContext {
    /**
     * 命令参数列表
     */
    @Getter
    private final List<String> arguments;

    /**
     * 终端回复处理器
     */
    private final Consumer<String> output;

    public ConsoleCommandContext(List<String> arguments, Consumer<String> output) {
        this.arguments = List.copyOf(arguments);
        this.output = output;
    }

    /**
     * 向终端回复文本
     * @param message 回复内容
     */
    public void reply(String message) {
        output.accept(message);
    }
}
