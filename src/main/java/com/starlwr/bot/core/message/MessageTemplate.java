package com.starlwr.bot.core.message;

import com.starlwr.bot.core.message.element.At;
import com.starlwr.bot.core.message.element.Base64Image;
import com.starlwr.bot.core.message.element.Face;
import com.starlwr.bot.core.message.element.MessageElement;
import com.starlwr.bot.core.message.element.PathImage;
import com.starlwr.bot.core.message.element.Reply;
import com.starlwr.bot.core.message.element.Text;
import com.starlwr.bot.core.message.element.UrlImage;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 消息模板
 *
 * <ul>
 *     <li>{next}：消息分条</li>
 *     <li>{face=1}：表情</li>
 *     <li>{at=all}：@全体成员</li>
 *     <li>{at=123456}：@指定成员</li>
 *     <li>{reply=...}：引用消息</li>
 *     <li>{image_url=https://example.com/image.jpg}：网络图片</li>
 *     <li>{image_path=/opt/image.jpg}：本地图片</li>
 *     <li>{image_base64=...}：Base64 图片</li>
 * </ul>
 */
public final class MessageTemplate {
    /**
     * 分条后的消息元素列表
     */
    private final List<List<MessageElement>> parts;

    /**
     * 占位符元素
     */
    @RequiredArgsConstructor
    private static class Placeholder implements MessageElement {
        /**
         * 变量名
         */
        private final String name;
    }

    private MessageTemplate(List<List<MessageElement>> parts) {
        this.parts = List.copyOf(parts);
    }

    /**
     * 编译消息模板
     * @param template 模板字符串
     * @return 消息模板
     */
    public static MessageTemplate compile(@NonNull String template) {
        List<List<MessageElement>> parts = new ArrayList<>();
        List<MessageElement> part = new ArrayList<>();

        int textStart = 0;
        int placeholderStart = -1;
        for (int i = 0; i < template.length(); i++) {
            char character = template.charAt(i);
            if (character == '{') {
                placeholderStart = i;
                continue;
            }
            if (character != '}' || placeholderStart < 0) {
                continue;
            }

            String placeholder = template.substring(placeholderStart + 1, i);
            MessageElement element = parseElement(placeholder);
            if (textStart < placeholderStart) {
                part.add(new Text(template.substring(textStart, placeholderStart)));
            }
            if ("next".equals(placeholder)) {
                parts.add(List.copyOf(part));
                part.clear();
            } else {
                part.add(Objects.requireNonNullElseGet(element, () -> new Placeholder(placeholder)));
            }

            textStart = i + 1;
            placeholderStart = -1;
        }
        if (textStart < template.length()) {
            part.add(new Text(template.substring(textStart)));
        }
        parts.add(List.copyOf(part));

        return new MessageTemplate(parts);
    }

    /**
     * 检查模板是否包含指定占位符变量
     * @param name 变量名
     * @return 模板是否包含指定变量
     */
    public boolean hasVariable(String name) {
        return parts.stream()
                .flatMap(List::stream)
                .anyMatch(element -> element instanceof Placeholder placeholder && placeholder.name.equals(name));
    }

    /**
     * 渲染无占位符变量的消息模板
     * @return 分条后的消息元素列表
     */
    public List<List<MessageElement>> render() {
        return render(Map.of());
    }

    /**
     * 渲染含占位符变量的消息模板
     * @param values 变量值映射
     * @return 分条后的消息元素列表
     */
    public List<List<MessageElement>> render(@NonNull Map<String, MessageElement> values) {
        List<List<MessageElement>> messages = new ArrayList<>();

        for (List<MessageElement> part : parts) {
            List<MessageElement> elements = new ArrayList<>();
            for (MessageElement element : part) {
                if (element instanceof Placeholder placeholder) {
                    element = values.getOrDefault(placeholder.name, new Text("{" + placeholder.name + "}"));
                }
                if (element != null && (!(element instanceof Text text) || StringUtils.isNotEmpty(text.getText()))) {
                    elements.add(element);
                }
            }

            if (CollectionUtils.isNotEmpty(elements)) {
                messages.add(List.copyOf(elements));
            }
        }

        return List.copyOf(messages);
    }

    /**
     * 解析内置消息占位符
     * @param token 占位符内容
     * @return 消息元素，无法识别时返回 null
     */
    private static MessageElement parseElement(String token) {
        int separator = token.indexOf('=');
        if (separator < 0) {
            return null;
        }

        String value = token.substring(separator + 1);
        if (StringUtils.isBlank(value)) {
            return null;
        }

        return switch (token.substring(0, separator)) {
            case "at" -> new At(value);
            case "reply" -> new Reply(value);
            case "face" -> new Face(value);
            case "image_url" -> new UrlImage(value);
            case "image_path" -> new PathImage(value);
            case "image_base64" -> new Base64Image(value);
            default -> null;
        };
    }
}
