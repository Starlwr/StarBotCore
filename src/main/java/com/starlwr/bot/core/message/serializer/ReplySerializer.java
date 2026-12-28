package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.Reply;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 引用元素序列化器
 */
@Component
public class ReplySerializer implements MessageElementSerializer<Reply> {
    @Override
    public Class<Reply> getType() {
        return Reply.class;
    }

    @Override
    public String getTypeName() {
        return "reply";
    }

    @Override
    public Map<String, String> encode(Reply element) {
        return Map.of("type", getTypeName(), "value", element.getMessageId());
    }

    @Override
    public Reply decode(Map<String, String> data) {
        String value = data.get("value");
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("消息段值不能为空或空白：" + data);
        }
        return new Reply(value);
    }
}
