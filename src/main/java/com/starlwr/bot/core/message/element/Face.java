package com.starlwr.bot.core.message.element;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * 表情元素
 */
@Getter
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
public final class Face implements MessageElement {
    /**
     * 表情 ID
     */
    @NonNull
    private final String id;

    @Override
    public String getDisplay() {
        return "[表情:" + id + "]";
    }
}
