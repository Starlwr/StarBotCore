package com.starlwr.bot.core.push.model;

import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.annotation.JSONField;
import com.starlwr.bot.core.event.StarBotExternalBaseEvent;
import com.starlwr.bot.core.message.MessageTemplate;
import com.starlwr.bot.core.push.handler.StarBotEventHandler;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 推送消息
 */
@Getter
@Setter
public class PushMessage {
    /**
     * 关联的推送目标
     */
    @JSONField(serialize = false)
    private PushTarget target;

    /**
     * 事件处理器全类名
     */
    private String handler;

    /**
     * 事件处理器实例，自动根据事件处理器解析
     */
    @JSONField(serialize = false)
    private StarBotEventHandler handlerInstance;

    /**
     * 事件处理器处理的事件类型，自动根据事件处理器解析
     */
    @JSONField(serialize = false)
    private Class<? extends StarBotExternalBaseEvent> eventClass;

    /**
     * JSON 格式推送参数
     */
    private String params;

    /**
     * 推送参数解析后的 JSON 对象，自动根据 params 参数解析
     */
    @JSONField(serialize = false)
    private JSONObject paramsJsonObject;

    /**
     * 已编译的消息模板映射
     */
    @JSONField(serialize = false, deserialize = false)
    @Getter(AccessLevel.NONE)
    private final Map<String, MessageTemplate> messageTemplates = new ConcurrentHashMap<>();

    /**
     * 是否启用
     */
    private Boolean enabled;

    /**
     * 获取消息模板，首次获取时自动编译
     * @param name 消息模板参数名
     * @return 消息模板
     */
    public MessageTemplate getMessageTemplate(String name) {
        return messageTemplates.computeIfAbsent(name, key -> {
            Object value = paramsJsonObject == null ? null : paramsJsonObject.get(key);
            String template = value instanceof String text ? text : null;
            return MessageTemplate.compile(Objects.requireNonNull(template, "未找到消息模板：" + key));
        });
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PushMessage that)) return false;
        return Objects.equals(handler, that.handler) && Objects.equals(params, that.params);
    }

    @Override
    public int hashCode() {
        return Objects.hash(handler, params);
    }

    @Override
    public String toString() {
        return "PushMessage(" + "handler=" + handler + ", params=" + params + ", enabled=" + enabled + ")";
    }
}
