package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.Base64Image;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Base64 图片元素序列化器
 */
@Component
public class Base64ImageSerializer implements MessageElementSerializer<Base64Image> {
    @Override
    public Class<Base64Image> getType() {
        return Base64Image.class;
    }

    @Override
    public String getTypeName() {
        return "image_base64";
    }

    @Override
    public Map<String, String> encode(Base64Image element) {
        return Map.of("type", getTypeName(), "value", element.getBase64());
    }

    @Override
    public Base64Image decode(Map<String, String> data) {
        String value = data.get("value");
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("消息段值不能为空或空白：" + data);
        }
        return new Base64Image(value);
    }
}
