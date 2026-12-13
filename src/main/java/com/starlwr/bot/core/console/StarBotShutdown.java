package com.starlwr.bot.core.console;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * StarBot 关闭服务
 */
@Slf4j
public class StarBotShutdown {
    /**
     * 是否已请求关闭
     */
    private final AtomicBoolean requested = new AtomicBoolean();

    /**
     * 关闭完成信号
     */
    private final CountDownLatch closed = new CountDownLatch(1);

    /**
     * 终端清理操作
     */
    private volatile Runnable closeTerminal = () -> {};

    /**
     * 应用容器
     */
    private ConfigurableApplicationContext application;

    /**
     * 接管应用退出时的清理
     * @param context 应用容器
     */
    public void attach(ConfigurableApplicationContext context) {
        application = context;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (begin()) {
                closeApplication();
            } else {
                try {
                    closed.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "StarBot JVM shutdown"));
    }

    /**
     * 注册终端清理操作
     * @param action 终端清理操作
     */
    public void attachTerminal(Runnable action) {
        closeTerminal = action;
        if (isRequested()) {
            action.run();
        }
    }

    /**
     * 请求正常关闭
     */
    public void stop() {
        request(false);
    }

    /**
     * 处理终端中断
     */
    public void interrupt() {
        request(true);
    }

    /**
     * 查询关闭状态
     * @return 是否已请求关闭
     */
    public boolean isRequested() {
        return requested.get();
    }

    /**
     * 关闭应用或处理重复中断
     * @param interrupt 是否来自终端中断
     */
    private void request(boolean interrupt) {
        if (!begin()) {
            if (interrupt) {
                Runtime.getRuntime().halt(1);
            }
            return;
        }
        new Thread(() -> {
            closeApplication();
            System.exit(0);
        }, "StarBot shutdown").start();
    }

    /**
     * 开始关闭并启动超时看门狗
     * @return 是否首次请求关闭
     */
    private boolean begin() {
        if (!requested.compareAndSet(false, true)) {
            return false;
        }
        Thread watchdog = new Thread(() -> {
            try {
                TimeUnit.SECONDS.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Runtime.getRuntime().halt(1);
        }, "StarBot Shutdown Watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        return true;
    }

    /**
     * 关闭应用容器并释放终端
     */
    private void closeApplication() {
        try {
            log.info("正在退出 StarBot");
            application.close();
        } finally {
            try {
                closeTerminal.run();
            } finally {
                closed.countDown();
            }
        }
    }
}
