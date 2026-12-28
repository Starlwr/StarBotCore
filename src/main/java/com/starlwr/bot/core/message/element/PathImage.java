package com.starlwr.bot.core.message.element;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * 本地图片元素
 */
@Getter
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
public final class PathImage extends Image {
    /**
     * 图片路径
     */
    @NonNull
    private final String path;
}
