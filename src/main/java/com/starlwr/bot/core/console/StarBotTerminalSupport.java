package com.starlwr.bot.core.console;

import java.util.Locale;

/**
 * StarBot 终端能力
 */
public class StarBotTerminalSupport {
    private StarBotTerminalSupport() {
    }

    /**
     * 判断 JVM 是否连接了交互终端
     * @return 是否连接交互终端
     */
    public static boolean isInteractive() {
        return System.console() != null && (isWindows() || !"dumb".equals(System.getenv("TERM")));
    }

    /**
     * 判断当前系统是否为 Windows
     * @return 是否为 Windows
     */
    public static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}
