package com.starlwr.bot.core.plugin;

/**
 * 插件类加载器上下文
 */
public class PluginClassLoaderContext implements AutoCloseable {
    /**
     * 执行任务的线程
     */
    private final Thread thread;

    /**
     * 线程原有的上下文类加载器
     */
    private final ClassLoader previousClassLoader;

    private PluginClassLoaderContext(ClassLoader pluginClassLoader) {
        thread = Thread.currentThread();
        previousClassLoader = thread.getContextClassLoader();

        ClassLoader parent = previousClassLoader;
        while (parent != null && parent != pluginClassLoader) {
            parent = parent.getParent();
        }

        if (parent != pluginClassLoader) {
            thread.setContextClassLoader(pluginClassLoader);
        }
    }

    @Override
    public void close() {
        thread.setContextClassLoader(previousClassLoader);
    }

    /**
     * 设置当前线程的插件类加载器上下文，应使用 try-with-resources 调用
     * @param pluginClassLoader 插件类加载器
     * @return 关闭时恢复原类加载器的上下文
     */
    public static PluginClassLoaderContext open(ClassLoader pluginClassLoader) {
        return new PluginClassLoaderContext(pluginClassLoader);
    }
}
