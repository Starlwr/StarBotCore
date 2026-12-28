package com.starlwr.bot.core.message.element;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * @ 元素
 */
@Getter
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
public final class At implements MessageElement {
    /**
     * 提及目标
     */
    @NonNull
    private final String target;

    @Override
    public String getDisplay() {
        return isAtAll() ? "@全体成员 " : "@" + target;
    }

    /**
     * 判断是否为 @全体成员
     * @return 是否为 @全体成员
     */
    public boolean isAtAll() {
        return "all".equals(target);
    }
}
