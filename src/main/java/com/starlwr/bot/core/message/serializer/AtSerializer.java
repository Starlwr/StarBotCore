package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.At;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * @ 元素序列化器
 */
@Component
public class AtSerializer implements MessageElementSerializer<At> {
    @Override
    public Class<At> getType() {
        return At.class;
    }

    @Override
    public String getTypeName() {
        return "at";
    }

    @Override
    public Map<String, String> encode(At element) {
        return Map.of("type", getTypeName(), "value", element.getTarget());
    }

    @Override
    public At decode(Map<String, String> data) {
        String value = data.get("value");
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("消息段值不能为空或空白：" + data);
        }
        return new At(value);
    }
}
