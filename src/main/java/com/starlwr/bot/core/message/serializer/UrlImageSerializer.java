package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.UrlImage;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 网络图片元素序列化器
 */
@Component
public class UrlImageSerializer implements MessageElementSerializer<UrlImage> {
    @Override
    public Class<UrlImage> getType() {
        return UrlImage.class;
    }

    @Override
    public String getTypeName() {
        return "image_url";
    }

    @Override
    public Map<String, String> encode(UrlImage element) {
        return Map.of("type", getTypeName(), "value", element.getUrl());
    }

    @Override
    public UrlImage decode(Map<String, String> data) {
        String value = data.get("value");
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("消息段值不能为空或空白：" + data);
        }
        return new UrlImage(value);
    }
}
