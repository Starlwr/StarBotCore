package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.At;
import com.starlwr.bot.core.message.element.Base64Image;
import com.starlwr.bot.core.message.element.Face;
import com.starlwr.bot.core.message.element.MessageElement;
import com.starlwr.bot.core.message.element.PathImage;
import com.starlwr.bot.core.message.element.Reply;
import com.starlwr.bot.core.message.element.Text;
import com.starlwr.bot.core.message.element.UrlImage;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 消息序列化服务测试
 */
class MessageSerializerServiceTest {
    /**
     * 验证内置序列化器的自动注册、消息段编解码及异常参数处理
     */
    @Test
    void discoversBuiltInSerializersAndPreservesProtocol() {
        try (var context = new AnnotationConfigApplicationContext("com.starlwr.bot.core.message.serializer")) {
            var serializerService = context.getBean(MessageSerializerService.class);
            List<MessageElement> elements = List.of(new Text("{at=all}{next}"), new At("all"), new At("100"), new Face("002"), new Face("custom:wave"),
                    new Reply("42"), new UrlImage("https://example.com/{cover}.png"), new PathImage("D:/cover.png"),
                    new Base64Image("YWJj"), new Text(""));

            var segments = serializerService.encode(elements);

            assertEquals(List.of(
                    Map.of("type", "text", "value", "{at=all}{next}"),
                    Map.of("type", "at", "value", "all"),
                    Map.of("type", "at", "value", "100"),
                    Map.of("type", "face", "value", "002"),
                    Map.of("type", "face", "value", "custom:wave"),
                    Map.of("type", "reply", "value", "42"),
                    Map.of("type", "image_url", "value", "https://example.com/{cover}.png"),
                    Map.of("type", "image_path", "value", "D:/cover.png"),
                    Map.of("type", "image_base64", "value", "YWJj"),
                    Map.of("type", "text", "value", "")
            ), segments);
            assertEquals(elements, serializerService.decode(segments));

            var textSegment = Map.of("type", "text");
            var textError = assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(textSegment)));
            assertEquals("消息段值不能为 null：" + textSegment, textError.getCause().getMessage());
            for (String type : List.of("at", "face", "reply", "image_url", "image_path", "image_base64")) {
                var missingSegment = Map.of("type", type);
                var missingError = assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(missingSegment)));
                assertEquals("消息段值不能为空或空白：" + missingSegment, missingError.getCause().getMessage());
                var segment = Map.of("type", type, "value", " ");
                var error = assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(segment)));
                assertEquals("消息段值不能为空或空白：" + segment, error.getCause().getMessage());
            }
            Map<String, String> nullSegment = new HashMap<>();
            nullSegment.put("type", "at");
            nullSegment.put("value", null);
            var error = assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(nullSegment)));
            assertEquals("消息段值不能为空或空白：" + nullSegment, error.getCause().getMessage());
            nullSegment.put("type", "text");
            var nullTextError = assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(nullSegment)));
            assertEquals("消息段值不能为 null：" + nullSegment, nullTextError.getCause().getMessage());
        }
    }

    /**
     * 验证解码时将完整消息段传入序列化器
     */
    @Test
    void passesCompleteSegmentToSerializer() {
        Map<String, String> segment = Map.of("type", "text", "value", "通知");
        var serializer = new TextSerializer() {
            @Override
            public Text decode(Map<String, String> data) {
                assertEquals(segment, data);
                return super.decode(data);
            }
        };
        var serializerService = new MessageSerializerService(List.of(serializer));

        assertEquals(List.of(new Text("通知")), serializerService.decode(List.of(segment)));
    }

    /**
     * 验证注册序列化器时拒绝重复的元素类型或无效的类型名称
     */
    @Test
    void rejectsDuplicateTypesAndElementClasses() {
        var duplicateType = new AtSerializer() {
            @Override
            public String getTypeName() {
                return "text";
            }
        };
        var duplicateElement = new TextSerializer() {
            @Override
            public String getTypeName() {
                return "other_text";
            }
        };
        var blankType = new TextSerializer() {
            @Override
            public String getTypeName() {
                return " ";
            }
        };

        var typeError = assertThrows(IllegalArgumentException.class,
                () -> new MessageSerializerService(List.of(new TextSerializer(), duplicateType)));
        assertTrue(typeError.getMessage().contains("text"));
        assertTrue(typeError.getMessage().contains(TextSerializer.class.getName()));
        assertTrue(typeError.getMessage().contains(duplicateType.getClass().getName()));
        var elementError = assertThrows(IllegalArgumentException.class,
                () -> new MessageSerializerService(List.of(new TextSerializer(), duplicateElement)));
        assertTrue(elementError.getMessage().contains(Text.class.getName()));
        assertTrue(elementError.getMessage().contains(duplicateElement.getClass().getName()));
        assertThrows(IllegalArgumentException.class, () -> new MessageSerializerService(List.of(blankType)));
    }

    /**
     * 验证编解码时拒绝未注册的消息元素和未知类型的消息段
     */
    @Test
    void rejectsUnregisteredElementsAndUnknownSegments() {
        var serializerService = new MessageSerializerService(List.of(new TextSerializer()));

        assertThrows(IllegalArgumentException.class, () -> serializerService.encode(List.of(new At("all"))));
        assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(Map.of("type", "unknown", "value", "data"))));
        assertThrows(IllegalArgumentException.class, () -> serializerService.decode(List.of(Map.of("value", "data"))));
    }
}
