package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.PathImage;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 本地图片元素序列化器
 */
@Component
public class PathImageSerializer implements MessageElementSerializer<PathImage> {
    @Override
    public Class<PathImage> getType() {
        return PathImage.class;
    }

    @Override
    public String getTypeName() {
        return "image_path";
    }

    @Override
    public Map<String, String> encode(PathImage element) {
        return Map.of("type", getTypeName(), "value", element.getPath());
    }

    @Override
    public PathImage decode(Map<String, String> data) {
        String value = data.get("value");
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("消息段值不能为空或空白：" + data);
        }
        return new PathImage(value);
    }
}
