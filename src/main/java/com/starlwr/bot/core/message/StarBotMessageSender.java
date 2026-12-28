package com.starlwr.bot.core.message;

import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.http.HttpService;
import com.starlwr.bot.core.message.serializer.MessageSerializerService;
import com.starlwr.bot.core.plugin.PluginClassLoaderContext;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.BeanClassLoaderAware;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.function.Predicate;

/**
 * StarBot 消息发送器
 */
@Slf4j
@Service
public class StarBotMessageSender implements BeanClassLoaderAware {
    private ClassLoader classLoader;

    private final HttpService http;

    private final StarBotSenderService senderService;

    private final MessageSerializerService serializerService;

    private final ExecutorService executor = Executors.newCachedThreadPool();

    private final Map<String, BlockingQueue<Message>> queueMap = new ConcurrentHashMap<>();

    private final Map<String, Future<?>> platformTasks = new ConcurrentHashMap<>();

    @Autowired
    public StarBotMessageSender(HttpService http, StarBotSenderService senderService, MessageSerializerService serializerService) {
        this.http = http;
        this.senderService = senderService;
        this.serializerService = serializerService;
    }

    @Override
    public void setBeanClassLoader(@NonNull ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /**
     * 停止平台发送线程
     */
    @Order(0)
    @EventListener(ContextClosedEvent.class)
    public void close() {
        executor.shutdownNow();
    }

    /**
     * 将消息加入至消息队列
     * @param message 消息
     */
    public void send(Message message) {
        Optional<Sender> optionalSender = senderService.getSender(message.getPlatform());
        if (optionalSender.isEmpty()) {
            log.warn("未找到 {} 推送平台配置，请检查配置文件是否正确配置，已丢弃消息：[{}] {}：{}", message.getPlatform(), message.getType().getStr(), message.getNum(), message.getDisplay());
            return;
        }

        BlockingQueue<Message> queue = queueMap.computeIfAbsent(message.getPlatform(), k -> {
            BlockingQueue<Message> newQueue = new LinkedBlockingQueue<>();
            startPlatformThread(optionalSender.get(), newQueue);
            return newQueue;
        });

        try {
            queue.put(message);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 启动平台发送线程
     * @param sender 推送平台信息
     * @param queue 消息队列
     */
    private void startPlatformThread(Sender sender, BlockingQueue<Message> queue) {
        platformTasks.computeIfAbsent(sender.getName(), p -> executor.submit(() -> {
            Thread.currentThread().setName("sender-" + sender.getName());
            log.info("{} 平台消息发送线程已启动", sender.getName());
            long delay = sender.getDelay();
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Message message = queue.take();
                    try (PluginClassLoaderContext ignored = PluginClassLoaderContext.open(classLoader)) {
                        doSend(sender, message);
                    }
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    log.error("{} 平台消息发送异常", sender.getName(), e);
                }
            }
            return null;
        }));
    }

    /**
     * 发送消息
     * @param sender 推送平台信息
     * @param message 消息
     */
    private void doSend(Sender sender, Message message) {
        Map<String, String> headers = new HashMap<>();
        if (StringUtils.isNotBlank(sender.getToken())) {
            headers.put("Authorization", "Bearer " + sender.getToken());
        }

        for (Predicate<Message> interceptor : message.getOnBeforeSendInterceptors()) {
            if (!interceptor.test(message)) {
                log.info("已取消发送消息：StarBot -> {}（[{}] {}） [{}]：{}", sender.getName(), message.getType().getStr(), message.getNum(), message.getSequence(), message.getDisplay());
                return;
            }
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("platform", message.getPlatform());
        params.put("type", message.getType().getCode());
        params.put("num", message.getNum());
        try {
            params.put("segments", serializerService.encode(message.getElements()));
        } catch (IllegalArgumentException e) {
            completeSend(sender, message, JSONObject.of("code", -1, "message", e.getMessage()));
            return;
        }
        params.put("sequence", message.getSequence());
        params.put("create_time", message.getCreateTime().toEpochMilli());

        JSONObject result = http.postJson(sender.getUrl(), headers, params);
        completeSend(sender, message, result);
    }

    /**
     * 根据发送结果更新消息并执行回调
     * @param sender 推送平台信息
     * @param message 消息
     * @param result 发送结果
     */
    private void completeSend(Sender sender, Message message, JSONObject result) {
        message.setCompleteTime(Instant.now());

        for (Runnable callback : message.getOnCompleteCallbacks()) {
            try {
                callback.run();
            } catch (Exception e) {
                log.error("执行消息发送完毕回调异常：[{}]{}", message.getSequence(), message.getDisplay(), e);
            }
        }

        if (result.getInteger("code") == 0) {
            message.setId(result.getString("id"));
            log.info("StarBot -> {}（[{}] {}） [{}]：{}", sender.getName(), message.getType().getStr(), message.getNum(), message.getSequence(), message.getDisplay());

            for (Runnable callback : message.getOnSuccessCallbacks()) {
                try {
                    callback.run();
                } catch (Exception e) {
                    log.error("执行消息发送成功回调异常：[{}]{}", message.getSequence(), message.getDisplay(), e);
                }
            }
        } else {
            log.error("消息发送失败（{}）：StarBot -> {}（[{}] {}） [{}]：{}", result.getString("message"), sender.getName(), message.getType().getStr(), message.getNum(), message.getSequence(), message.getDisplay());

            for (Runnable callback : message.getOnFailureCallbacks()) {
                try {
                    callback.run();
                } catch (Exception e) {
                    log.error("执行消息发送失败回调异常：[{}]{}", message.getSequence(), message.getDisplay(), e);
                }
            }
        }
    }
}
