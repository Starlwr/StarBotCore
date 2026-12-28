package com.starlwr.bot.core.message;

import com.starlwr.bot.core.message.element.At;
import com.starlwr.bot.core.message.element.Base64Image;
import com.starlwr.bot.core.message.element.Face;
import com.starlwr.bot.core.message.element.PathImage;
import com.starlwr.bot.core.message.element.Reply;
import com.starlwr.bot.core.message.element.Text;
import com.starlwr.bot.core.message.element.UrlImage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 消息测试
 */
class MessageTest {
    /**
     * 验证根据消息元素列表创建消息时合并相邻文本
     */
    @Test
    void mergesAdjacentTextWhenCreatingMessagesFromElements() {
        UrlImage image = new UrlImage("https://example.com/cover.png");
        At atAll = new At("all");
        var messages = Message.create("onebot", PushTargetType.GROUP, "1", List.of(
                List.of(new Text("直播 "), new Text("{at=all}"), image, new Text("图"), new Text("片"), atAll, new Text("\n")),
                List.of(new Text("{next}"), new Text("后续"))
        ));

        assertEquals(List.of(new Text("直播 {at=all}"), image, new Text("图片"), atAll, new Text("\n")), messages.get(0).getElements());
        assertEquals(List.of(new Text("{next}后续")), messages.get(1).getElements());
        assertSame(messages.get(1), messages.get(0).getNext());
    }

    /**
     * 验证修改消息元素后合并相邻文本
     */
    @Test
    void mergesAdjacentTextAfterChangingElements() {
        var elements = new ArrayList<>(List.of(new Text("通知 "), new At("all"), new Text("{at=all}")));
        var message = Message.create("onebot", PushTargetType.GROUP, "1", List.of(elements)).get(0);
        elements.removeIf(element -> element instanceof At at && at.isAtAll());
        message.setElements(elements);

        assertEquals(List.of(new Text("通知 {at=all}")), message.getElements());
    }

    /**
     * 验证创建消息时跳过空分段
     */
    @Test
    void skipsNullAndEmptyMessageParts() {
        var messages = Message.create("onebot", PushTargetType.GROUP, "1", Arrays.asList(
                List.of(new Text("第一条")), null, List.of(), List.of(new Text("第二条"))
        ));

        assertEquals(2, messages.size());
        assertEquals(List.of(new Text("第一条")), messages.get(0).getElements());
        assertEquals(List.of(new Text("第二条")), messages.get(1).getElements());
        assertSame(messages.get(1), messages.get(0).getNext());
        assertSame(messages.get(0), messages.get(1).getPrevious());
    }

    /**
     * 验证各内置消息元素在日志中的展示内容
     */
    @Test
    void displaysBuiltInMessageElements() {
        var message = Message.create("onebot", PushTargetType.GROUP, "1", List.of(List.of(
                new Reply("42"), new Text("通知"), new At("all"), new At("123"), new Face("1"),
                new UrlImage("https://example.com/image.png"), new PathImage("/image.png"), new Base64Image("aGVsbG8=")
        ))).get(0);

        assertEquals("[回复:42]通知@全体成员 @123[表情:1][图片][图片][图片]", message.getDisplay());
        assertEquals("", Message.create("onebot", PushTargetType.GROUP, "1", " \n").get(0).getDisplay());
    }
}
