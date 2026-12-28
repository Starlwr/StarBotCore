package com.starlwr.bot.core.message.element;

/**
 * 消息元素
 */
public interface MessageElement {
    /**
     * 获取消息元素的展示字符串
     * @return 消息元素的展示字符串
     */
    default String getDisplay() {
        return "[" + getClass().getSimpleName() + "]";
    }
}
