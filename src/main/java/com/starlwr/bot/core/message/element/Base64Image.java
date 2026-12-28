package com.starlwr.bot.core.message.element;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * Base64 图片元素
 */
@Getter
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
public final class Base64Image extends Image {
    /**
     * Base64 数据
     */
    @NonNull
    private final String base64;
}
