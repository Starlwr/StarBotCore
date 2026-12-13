package com.starlwr.bot.core.event.multicaster;

import com.starlwr.bot.core.event.StarBotBaseEvent;
import com.starlwr.bot.core.plugin.PluginClassLoaderContext;
import lombok.NonNull;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;

/**
 * 可中断事件发布器
 */
public class InterruptibleEventMulticaster extends SimpleApplicationEventMulticaster {
    /**
     * 类加载器
     */
    private ClassLoader classLoader;

    @Override
    public void setBeanClassLoader(@NonNull ClassLoader classLoader) {
        super.setBeanClassLoader(classLoader);
        this.classLoader = classLoader;
    }

    @Override
    protected void invokeListener(@NonNull ApplicationListener<?> listener, @NonNull ApplicationEvent event) {
        if (event instanceof StarBotBaseEvent stoppableEvent && stoppableEvent.isStopped()) {
            return;
        }

        try (PluginClassLoaderContext ignored = PluginClassLoaderContext.open(classLoader)) {
            super.invokeListener(listener, event);
        }
    }
}
