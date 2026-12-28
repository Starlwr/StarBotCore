package com.starlwr.bot.core.message;

import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.http.HttpService;
import com.starlwr.bot.core.message.element.At;
import com.starlwr.bot.core.message.element.MessageElement;
import com.starlwr.bot.core.message.element.Text;
import com.starlwr.bot.core.message.serializer.AtSerializer;
import com.starlwr.bot.core.message.serializer.MessageSerializerService;
import com.starlwr.bot.core.message.serializer.TextSerializer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * StarBot 消息发送器测试
 */
class StarBotMessageSenderTest {
    /**
     * 验证发送前拦截器执行结束后编码消息元素
     */
    @Test
    void serializesTheElementsAfterInterception() throws Exception {
        var http = mock(HttpService.class);
        var senders = mock(StarBotSenderService.class);
        var config = new Sender("onebot", "http://example.com/onebot/send");
        when(senders.getSender("onebot")).thenReturn(Optional.of(config));
        var request = new CompletableFuture<Map<?, ?>>();
        when(http.postJson(eq(config.getUrl()), anyMap(), any())).thenAnswer(call -> {
            request.complete(call.getArgument(2));
            return JSONObject.of("code", 0);
        });

        var serializerService = new MessageSerializerService(List.of(new AtSerializer(), new TextSerializer()));
        var sender = new StarBotMessageSender(http, senders, serializerService);
        sender.setBeanClassLoader(getClass().getClassLoader());
        try {
            var message = Message.create("onebot", PushTargetType.GROUP, "100", "原标题").get(0);
            message.addOnBeforeSendInterceptor(current -> {
                current.setElements(List.of(new At("all"), new Text("{at=all}"), new Text("{next}")));
                return true;
            });

            sender.send(message);

            assertEquals(List.of(Map.of("type", "at", "value", "all"), Map.of("type", "text", "value", "{at=all}{next}")),
                    request.get(5, TimeUnit.SECONDS).get("segments"));
        } finally {
            sender.close();
        }
    }

    /**
     * 验证编码失败时执行相应回调并取消 HTTP 请求
     */
    @Test
    void completesFailedEncodingWithoutSendingHttpRequest() throws Exception {
        var http = mock(HttpService.class);
        var senders = mock(StarBotSenderService.class);
        when(senders.getSender("onebot")).thenReturn(Optional.of(new Sender("onebot", "http://example.com/onebot/send")));
        var sender = new StarBotMessageSender(http, senders, new MessageSerializerService(List.of(new TextSerializer())));
        sender.setBeanClassLoader(getClass().getClassLoader());
        try {
            var message = Message.create("onebot", PushTargetType.GROUP, "100",
                    List.of(List.of(new Text("通知"), new UnknownElement()))).get(0);
            var completed = new AtomicBoolean();
            var failed = new CompletableFuture<Void>();
            message.addOnCompleteCallback(() -> completed.set(true));
            message.addOnFailureCallback(() -> failed.complete(null));

            sender.send(message);
            failed.get(5, TimeUnit.SECONDS);

            assertTrue(completed.get());
            assertNotNull(message.getCompleteTime());
            assertEquals("通知[UnknownElement]", message.getDisplay());
            verifyNoInteractions(http);
        } finally {
            sender.close();
        }
    }

    private static class UnknownElement implements MessageElement {
    }
}
