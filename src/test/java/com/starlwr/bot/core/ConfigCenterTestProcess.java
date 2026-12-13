package com.starlwr.bot.core;

import java.io.IOException;
import java.io.OutputStream;

/**
 * 配置中心测试进程
 */
public class ConfigCenterTestProcess {
    /**
     * 启动配置中心，关闭标准输入时退出
     * @param args 启动参数
     */
    public static void main(String[] args) {
        Thread shutdown = new Thread(() -> {
            try {
                System.in.transferTo(OutputStream.nullOutputStream());
            } catch (IOException ignored) {
            }
            System.exit(0);
        });
        shutdown.setDaemon(true);
        shutdown.start();
        StarBotCoreApplication.main(args);
    }
}
