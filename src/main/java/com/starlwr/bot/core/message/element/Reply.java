package com.starlwr.bot.core.message.element;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * 引用元素
 */
@Getter
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
public final class Reply implements MessageElement {
    /**
     * 消息 ID
     */
    @NonNull
    private final String messageId;

    @Override
    public String getDisplay() {
        return "[回复:" + messageId + "]";
    }
}
