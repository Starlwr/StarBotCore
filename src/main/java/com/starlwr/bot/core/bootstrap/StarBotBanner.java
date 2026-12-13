package com.starlwr.bot.core.bootstrap;

import com.starlwr.bot.core.console.StarBotTerminalSupport;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * StarBot Banner
 */
public class StarBotBanner {
    /**
     * 是否已输出 StarBot Banner
     */
    private static boolean printed;

    private StarBotBanner() {
    }

    /**
     * 输出 StarBot Banner
     * @param args 启动参数
     */
    public static synchronized void print(String[] args) {
        // 检查 StarBot Banner 是否已输出或已关闭
        if (printed || "off".equalsIgnoreCase(System.getProperty("spring.main.banner-mode")) || Arrays.asList(args).contains("--spring.main.banner-mode=off")) {
            return;
        }

        String banner = getBanner();
        if (!banner.isEmpty()) {
            System.out.println(banner);
            System.out.println();
            printed = true;
        }
    }

    /**
     * 根据终端颜色设置读取 StarBot Banner
     * @return 带终端样式的 Banner，读取失败时为空字符串
     */
    public static String getBanner() {
        try (InputStream input = StarBotBanner.class.getResourceAsStream("/banner.txt")) {
            if (input == null) {
                return "";
            }
            String mode = System.getProperty("spring.output.ansi.enabled", "detect");
            boolean ansi = "always".equalsIgnoreCase(mode) || !"never".equalsIgnoreCase(mode) && StarBotTerminalSupport.isInteractive();
            String banner = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("${AnsiColor.YELLOW}", ansi ? "\033[33m" : "")
                    .replace("${AnsiColor.CYAN}", ansi ? "\033[36m" : "")
                    .replace("${AnsiStyle.ITALIC}", ansi ? "\033[3m" : "")
                    .replace("${AnsiStyle.NORMAL}", ansi ? "\033[0m" : "");
            return banner.stripTrailing() + (ansi ? "\033[0m" : "");
        } catch (IOException e) {
            System.err.println("无法读取 StarBot Banner：" + e.getMessage());
            return "";
        }
    }

    /**
     * 判断是否已输出 StarBot Banner
     * @return 是否已输出 StarBot Banner
     */
    public static synchronized boolean isPrinted() {
        return printed;
    }
}
