package com.starlwr.bot.core.message.element;

/**
 * 图片元素
 */
public abstract class Image implements MessageElement {
    @Override
    public String getDisplay() {
        return "[图片]";
    }
}
