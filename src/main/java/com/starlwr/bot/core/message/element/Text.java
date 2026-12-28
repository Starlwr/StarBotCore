package com.starlwr.bot.core.message.element;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * 文本元素
 */
@Getter
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
public final class Text implements MessageElement {
    /**
     * 文本
     */
    @NonNull
    private final String text;

    @Override
    public String getDisplay() {
        return text;
    }
}
