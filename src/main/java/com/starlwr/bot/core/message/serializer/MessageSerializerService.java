package com.starlwr.bot.core.message.serializer;

import com.starlwr.bot.core.message.element.MessageElement;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 消息序列化服务
 */
@Service
public class MessageSerializerService {
    /**
     * 消息元素类型与序列化器映射
     */
    private final Map<Class<? extends MessageElement>, MessageElementSerializer<?>> typeSerializers;

    /**
     * 消息元素类型名称与序列化器映射
     */
    private final Map<String, MessageElementSerializer<?>> typeNameSerializers;

    @Autowired
    public MessageSerializerService(List<MessageElementSerializer<?>> serializers) {
        Map<Class<? extends MessageElement>, MessageElementSerializer<?>> typeSerializers = new HashMap<>();
        Map<String, MessageElementSerializer<?>> typeNameSerializers = new HashMap<>();

        for (MessageElementSerializer<?> serializer : serializers) {
            String typeName = serializer.getTypeName();
            if (StringUtils.isBlank(typeName)) {
                throw new IllegalArgumentException("序列化器的消息元素类型名称不能为空：" + serializer.getClass().getName());
            }

            Class<? extends MessageElement> type = serializer.getType();
            if (type == null || !MessageElement.class.isAssignableFrom(type) || Modifier.isAbstract(type.getModifiers())) {
                throw new IllegalArgumentException("序列化器的消息元素类型无效：" + serializer.getClass().getName());
            }

            MessageElementSerializer<?> previous = typeNameSerializers.putIfAbsent(typeName, serializer);
            if (previous != null) {
                throw new IllegalArgumentException("消息元素类型名称 " + typeName + " 的序列化器重复：" + previous.getClass().getName() + "、" + serializer.getClass().getName());
            }
            previous = typeSerializers.putIfAbsent(type, serializer);
            if (previous != null) {
                throw new IllegalArgumentException("消息元素类型 " + type.getName() + " 的序列化器重复：" + previous.getClass().getName() + "、" + serializer.getClass().getName());
            }
        }

        this.typeSerializers = Map.copyOf(typeSerializers);
        this.typeNameSerializers = Map.copyOf(typeNameSerializers);
    }

    /**
     * 将消息元素列表编码为消息段列表
     * @param elements 消息元素列表
     * @return 消息段列表
     */
    public List<Map<String, String>> encode(List<? extends MessageElement> elements) {
        return elements.stream()
                .map(element -> encodeElement(element, typeSerializers.get(element.getClass())))
                .toList();
    }

    /**
     * 将消息段列表解码为消息元素列表
     * @param segments 消息段列表
     * @return 消息元素列表
     */
    public List<MessageElement> decode(List<Map<String, String>> segments) {
        return segments.stream()
                .map(this::decodeElement)
                .toList();
    }

    /**
     * 编码消息元素
     * @param element 消息元素
     * @param serializer 消息元素序列化器
     * @return 消息段数据
     */
    private <T extends MessageElement> Map<String, String> encodeElement(MessageElement element, MessageElementSerializer<T> serializer) {
        if (serializer == null) {
            throw new IllegalArgumentException("不支持的消息元素类型：" + element.getClass().getName());
        }

        try {
            return serializer.encode(serializer.getType().cast(element));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("编码消息元素失败：" + element.getClass().getName(), e);
        }
    }

    /**
     * 解码消息元素
     * @param segment 消息段数据
     * @return 消息元素
     */
    private MessageElement decodeElement(Map<String, String> segment) {
        String typeName = segment == null ? null : segment.get("type");
        if (typeName == null) {
            throw new IllegalArgumentException("消息段数据缺少类型字段");
        }

        MessageElementSerializer<?> serializer = typeNameSerializers.get(typeName);
        if (serializer == null) {
            throw new IllegalArgumentException("不支持的消息段数据类型：" + typeName);
        }

        try {
            return serializer.decode(segment);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("解码消息段失败：" + typeName, e);
        }
    }
}
