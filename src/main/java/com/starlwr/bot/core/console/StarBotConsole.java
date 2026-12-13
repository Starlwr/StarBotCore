package com.starlwr.bot.core.console;

import com.starlwr.bot.core.console.command.StarBotConsoleCommand;
import com.starlwr.bot.core.log.StarBotConsoleAppender;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.Parser;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.util.List;

/**
 * StarBot 交互终端
 */
@Slf4j
public class StarBotConsole {
    /**
     * 终端命令注册表
     */
    private final StarBotConsoleCommandRegistry commandRegistry;

    /**
     * 系统终端
     */
    private final Terminal terminal;

    /**
     * 终端读行器
     */
    private final LineReader reader;

    /**
     * StarBot 关闭服务
     */
    private final StarBotShutdown shutdown;

    private StarBotConsole(Terminal terminal, StarBotShutdown shutdown, StarBotConsoleCommandRegistry commandRegistry) {
        this.terminal = terminal;
        this.shutdown = shutdown;
        this.commandRegistry = commandRegistry;
        reader = LineReaderBuilder.builder().terminal(terminal).appName("StarBot").build();
        reader.option(LineReader.Option.DISABLE_EVENT_EXPANSION, true);
    }

    /**
     * 启动交互终端
     * @param application 已启动的应用容器
     * @param shutdown 关闭服务
     */
    public static void open(ConfigurableApplicationContext application, StarBotShutdown shutdown) {
        if (shutdown.isRequested()) {
            return;
        }

        // 打开系统终端，必要时使用基本终端
        Terminal terminal;
        TerminalBuilder builder = TerminalBuilder.builder()
                .name("StarBot")
                .system(true)
                .systemOutput(TerminalBuilder.SystemOutput.SysOut)
                .dumb(false);

        if (StarBotTerminalSupport.isWindows() && "dumb".equals(System.getenv("TERM"))) {
            builder.type("windows");
        }

        try {
            terminal = builder.build();
        } catch (IOException | RuntimeException | LinkageError e) {
            if (!StarBotTerminalSupport.isInteractive()) {
                return;
            }

            try {
                terminal = builder.dumb(true).build();
            } catch (IOException | RuntimeException | LinkageError fallback) {
                log.warn("无法启动交互终端：{}", fallback.getMessage());
                return;
            }
        }

        // 获取终端命令注册表
        StarBotConsoleCommandRegistry commandRegistry = application.getBean(StarBotConsoleCommandRegistry.class);
        StarBotConsole console = new StarBotConsole(terminal, shutdown, commandRegistry);

        // 接入终端信号和日志并启动命令读取线程
        terminal.handle(Terminal.Signal.INT, signal -> shutdown.interrupt());
        StarBotConsoleAppender.attach(console.reader);
        shutdown.attachTerminal(console::close);
        Thread input = new Thread(console::read, "StarBot Console");
        input.setDaemon(true);
        input.start();
    }

    /**
     * 读取并执行终端命令
     */
    private void read() {
        try {
            while (!shutdown.isRequested()) {
                String line = reader.readLine("starbot> ");
                if (!shutdown.isRequested()) {
                    dispatch(line.strip());
                }
            }
        } catch (UserInterruptException e) {
            shutdown.interrupt();
        } catch (EndOfFileException e) {
            StarBotConsoleAppender.detach(reader);
        }
    }

    /**
     * 解析并执行终端命令
     * @param line 命令
     */
    private void dispatch(String line) {
        if (StringUtils.isEmpty(line)) {
            return;
        }

        try {
            // 解析输入并查找命令
            List<String> words = reader.getParser().parse(line, line.length(), Parser.ParseContext.ACCEPT_LINE).words();
            if (CollectionUtils.isEmpty(words)) {
                return;
            }

            List<StarBotConsoleCommand> matches = commandRegistry.find(words.get(0));
            if (CollectionUtils.isEmpty(matches)) {
                reader.printAbove("未知的终端命令：" + words.get(0) + "，输入 help 查看所有可用终端命令");
                return;
            }

            // 筛选能够接收当前参数的命令
            List<String> arguments = words.subList(1, words.size());
            List<StarBotConsoleCommand> candidates = matches.stream()
                    .filter(command -> {
                        int expectedArgumentCount = command.getArgumentCount();
                        return expectedArgumentCount < 0 || expectedArgumentCount == arguments.size();
                    })
                    .toList();
            if (CollectionUtils.isEmpty(candidates)) {
                if (matches.size() == 1) {
                    reader.printAbove("用法：" + matches.get(0).getUsage());
                } else {
                    reader.printAbove(words.get(0) + " 的参数个数不匹配，当前输入了 " + arguments.size() + " 个参数");
                    printCommandList(matches);
                }
                return;
            }

            // 执行唯一匹配或选中的命令
            StarBotConsoleCommand command = candidates.size() == 1 ? candidates.get(0) : selectCommand(candidates);
            if (command != null && !shutdown.isRequested()) {
                command.execute(new ConsoleCommandContext(arguments, reader::printAbove));
            }
        } catch (UserInterruptException | EndOfFileException e) {
            throw e;
        } catch (Exception | LinkageError e) {
            log.error("终端命令执行失败", e);
        }
    }

    /**
     * 从多个匹配命令中选择一个命令
     * @param candidates 候选命令列表
     * @return 选中的命令，取消时返回 null
     */
    private StarBotConsoleCommand selectCommand(List<StarBotConsoleCommand> candidates) {
        // 显示匹配命令
        reader.printAbove("匹配到多个终端命令");
        printCommandList(candidates);

        // 读取命令编号，直到选中或取消
        while (!shutdown.isRequested()) {
            String input = reader.readLine("请选择命令编号（0 取消）> ").strip();
            if (StringUtils.isEmpty(input) || "0".equals(input)) {
                return null;
            }
            int choice = NumberUtils.toInt(input, -1);
            if (choice >= 1 && choice <= candidates.size()) {
                return candidates.get(choice - 1);
            }
            reader.printAbove("无效的命令编号");
        }
        return null;
    }

    /**
     * 按编号显示终端命令用法和简介
     * @param commands 终端命令列表
     */
    private void printCommandList(List<StarBotConsoleCommand> commands) {
        for (int index = 0; index < commands.size(); index++) {
            StarBotConsoleCommand command = commands.get(index);
            reader.printAbove((index + 1) + ". " + command.getUsage() + "  " + command.getDescription());
        }
    }

    /**
     * 清理终端读行器
     */
    private void close() {
        StarBotConsoleAppender.detach(reader);
        try {
            terminal.close();
        } catch (IOException e) {
            log.warn("关闭终端失败", e);
        }
    }
}
