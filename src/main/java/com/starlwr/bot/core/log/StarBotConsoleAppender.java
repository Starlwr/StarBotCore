package com.starlwr.bot.core.log;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import org.apache.commons.lang3.Strings;
import org.jline.reader.LineReader;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * StarBot 终端日志输出
 */
public class StarBotConsoleAppender extends ConsoleAppender<ILoggingEvent> {
    /**
     * 当前终端读行器
     */
    private static final AtomicReference<LineReader> ACTIVE_READER = new AtomicReference<>();

    /**
     * 将日志输出接入终端读行器
     * @param reader 读行器
     */
    public static void attach(LineReader reader) {
        ACTIVE_READER.set(reader);
    }

    /**
     * 恢复普通控制台输出
     * @param reader 读行器
     */
    public static void detach(LineReader reader) {
        ACTIVE_READER.compareAndSet(reader, null);
    }

    /**
     * 在命令输入行上方输出日志
     * @param event 日志事件
     */
    @Override
    protected void append(ILoggingEvent event) {
        LineReader reader = ACTIVE_READER.get();
        if (reader == null) {
            super.append(event);
            return;
        }

        // 根据日志模板生成文本并去除末尾换行符
        event.prepareForDeferredProcessing();
        String line = new String(getEncoder().encode(event), StandardCharsets.UTF_8);
        reader.printAbove(Strings.CS.removeEnd(line, line.endsWith("\r\n") ? "\r\n" : "\n"));
    }
}
