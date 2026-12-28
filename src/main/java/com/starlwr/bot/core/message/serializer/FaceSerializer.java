package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.Face;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 表情元素序列化器
 */
@Component
public class FaceSerializer implements MessageElementSerializer<Face> {
    @Override
    public Class<Face> getType() {
        return Face.class;
    }

    @Override
    public String getTypeName() {
        return "face";
    }

    @Override
    public Map<String, String> encode(Face element) {
        return Map.of("type", getTypeName(), "value", element.getId());
    }

    @Override
    public Face decode(Map<String, String> data) {
        String value = data.get("value");
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("消息段值不能为空或空白：" + data);
        }
        return new Face(value);
    }
}
