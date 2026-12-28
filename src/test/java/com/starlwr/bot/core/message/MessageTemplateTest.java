package com.starlwr.bot.core.message;

import com.starlwr.bot.core.message.element.At;
import com.starlwr.bot.core.message.element.Face;
import com.starlwr.bot.core.message.element.Text;
import com.starlwr.bot.core.message.element.UrlImage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 消息模板测试
 */
class MessageTemplateTest {
    /**
     * 验证重复变量替换、未绑定变量原样保留和空消息分段省略
     */
    @Test
    void rendersRepeatedVariablesAndSkipsExplicitlyEmptyParts() {
        var template = MessageTemplate.compile("{at=all}{title}{title}{unknown}{next}{cover}{next}尾部");
        Text title = new Text("直播 {at=all}{next}{cover}");

        var messages = Message.create("onebot", PushTargetType.GROUP, "1", template, Map.of("title", title, "cover", new Text("")));

        assertTrue(template.hasVariable("cover"));
        assertTrue(template.hasVariable("unknown"));
        assertFalse(template.hasVariable("at=all"));
        assertFalse(template.hasVariable("next"));
        assertEquals(List.of(new At("all"), new Text(title.getText() + title.getText() + "{unknown}")), messages.get(0).getElements());
        assertEquals(List.of(new Text("尾部")), messages.get(1).getElements());
        assertSame(messages.get(1), messages.get(0).getNext());
        assertSame(messages.get(0), messages.get(1).getPrevious());
        assertTrue(messages.get(0).getSequence() < messages.get(1).getSequence());
    }

    /**
     * 验证变量可绑定任意消息元素，未绑定变量原样保留
     */
    @Test
    void rendersUnboundVariablesLiterallyAndAcceptsAnyElementType() {
        var template = MessageTemplate.compile("{title}{cover}{face=custom:wave}{unknown}{next}{unbound}");

        assertEquals(List.of(
                List.of(new At("all"), new Text("封面"), new Face("custom:wave"), new Text("{unknown}")),
                List.of(new Text("{unbound}"))
        ), Message.create("onebot", PushTargetType.GROUP, "1", template,
                Map.of("title", new At("all"), "cover", new Text("封面")))
                .stream().map(Message::getElements).toList());
        assertEquals(List.of(List.of(new Text("{title}"))), MessageTemplate.compile("{title}").render());
        assertEquals(List.of(), MessageTemplate.compile("{title}{next}{title}").render(Map.of("title", new Text(""))));
    }

    /**
     * 验证未闭合的左花括号按文本处理，后续占位符仍正常解析
     */
    @Test
    void resumesParsingAfterAnUnclosedOpeningBrace() {
        var template = MessageTemplate.compile("{at=all{face=1}测试内容{next}{face=2}");
        assertEquals(List.of(
                List.of(new Text("{at=all"), new Face("1"), new Text("测试内容")),
                List.of(new Face("2"))
        ), template.render());
        assertEquals(template.render(), Message.create("onebot", PushTargetType.GROUP, "1", template)
                .stream().map(Message::getElements).toList());

        assertEquals(List.of(List.of(new Text("{uname"), new At("all"), new Text("直播"), new Text("今晚开播"))),
                MessageTemplate.compile("{uname{at=all}直播{title}").render(Map.of("title", new Text("今晚开播"))));
        assertEquals(List.of(List.of(new Text("{ 外层"), new Text("{内部}"), new Text(" }"))),
                MessageTemplate.compile("{ 外层{内部} }").render());
        assertEquals(List.of(List.of(new Text("内容{未闭合"))), MessageTemplate.compile("内容{未闭合").render());
    }

    /**
     * 验证根据模板创建消息时合并相邻文本并保留其他消息元素的位置
     */
    @Test
    void createsMessagesWithAdjacentTextMerged() {
        var template = MessageTemplate.compile("{uname} 开播：{title}{cover} 图文{at=all}提示{next}{title}{uname}");
        Text uname = new Text("主播");
        Text title = new Text("直播 {at=all}{next}\n");
        UrlImage cover = new UrlImage("https://example.com/cover.png");

        assertEquals(List.of(
                List.of(new Text("主播 开播：直播 {at=all}{next}\n"), cover, new Text(" 图文"), new At("all"), new Text("提示")),
                List.of(new Text("直播 {at=all}{next}\n主播"))
        ), Message.create("onebot", PushTargetType.GROUP, "1", template, Map.of("uname", uname, "title", title, "cover", cover))
                .stream().map(Message::getElements).toList());

        assertEquals(List.of(
                List.of(new Text("主播 开播：直播 {at=all}{next}\n 图文"), new At("all"), new Text("提示")),
                List.of(new Text("直播 {at=all}{next}\n主播"))
        ), Message.create("onebot", PushTargetType.GROUP, "1", template, Map.of("uname", uname, "title", title, "cover", new Text("")))
                .stream().map(Message::getElements).toList());
    }
}
