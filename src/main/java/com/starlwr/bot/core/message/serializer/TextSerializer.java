package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.Text;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 文本元素序列化器
 */
@Component
public class TextSerializer implements MessageElementSerializer<Text> {
    @Override
    public Class<Text> getType() {
        return Text.class;
    }

    @Override
    public String getTypeName() {
        return "text";
    }

    @Override
    public Map<String, String> encode(Text element) {
        return Map.of("type", getTypeName(), "value", element.getText());
    }

    @Override
    public Text decode(Map<String, String> data) {
        String value = data.get("value");
        if (value == null) {
            throw new IllegalArgumentException("消息段值不能为 null：" + data);
        }
        return new Text(value);
    }
}
