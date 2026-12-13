package com.starlwr.bot.core.plugin;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 插件类加载器上下文测试
 */
class PluginClassLoaderContextTest {
    /**
     * 任务正常结束时恢复线程原有的类加载器
     */
    @Test
    void restoresOriginalClassLoaderAfterTask() {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader plugin = new ClassLoader(original) {};

        try (PluginClassLoaderContext ignored = PluginClassLoaderContext.open(plugin)) {
            assertThat(thread.getContextClassLoader()).isSameAs(plugin);
        }
        assertThat(thread.getContextClassLoader()).isSameAs(original);
    }

    /**
     * 任务抛出异常时恢复线程原有的类加载器并保留异常
     */
    @Test
    void restoresOriginalClassLoaderWhenTaskThrows() {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader plugin = new ClassLoader(original) {};
        IllegalStateException failure = new IllegalStateException("插件任务异常");

        assertThatThrownBy(() -> {
            try (PluginClassLoaderContext ignored = PluginClassLoaderContext.open(plugin)) {
                assertThat(thread.getContextClassLoader()).isSameAs(plugin);
                throw failure;
            }
        }).isSameAs(failure);
        assertThat(thread.getContextClassLoader()).isSameAs(original);
    }

    /**
     * 使用可访问插件的子加载器并恢复任务修改的类加载器
     */
    @Test
    void keepsChildClassLoaderAndRestoresItAfterTask() {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader plugin = new ClassLoader(original) {};
        ClassLoader child = new ClassLoader(plugin) {};

        thread.setContextClassLoader(child);
        try {
            try (PluginClassLoaderContext ignored = PluginClassLoaderContext.open(plugin)) {
                assertThat(thread.getContextClassLoader()).isSameAs(child);
                thread.setContextClassLoader(original);
            }
            assertThat(thread.getContextClassLoader()).isSameAs(child);
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
