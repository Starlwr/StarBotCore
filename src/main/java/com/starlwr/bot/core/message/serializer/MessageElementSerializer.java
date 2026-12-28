package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.MessageElement;

import java.util.Map;

/**
 * 消息元素序列化器
 */
public interface MessageElementSerializer<T extends MessageElement> {
    /**
     * 消息元素类型
     * @return 消息元素类型
     */
    Class<T> getType();

    /**
     * 消息元素类型名称
     * @return 消息元素类型名称
     */
    String getTypeName();

    /**
     * 编码消息元素
     * @param element 消息元素
     * @return 完整消息段数据，包含 type 字段
     */
    Map<String, String> encode(T element);

    /**
     * 解码消息元素
     * @param data 完整消息段数据，包含 type 字段
     * @return 消息元素
     */
    T decode(Map<String, String> data);
}
