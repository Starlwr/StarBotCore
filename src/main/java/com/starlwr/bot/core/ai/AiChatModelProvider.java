package com.starlwr.bot.core.ai;

import org.springframework.ai.chat.model.ChatModel;

/**
 * AI 模型接口协议实现
 */
public interface AiChatModelProvider {
    /**
     * 获取接口协议
     * @return 接口协议
     */
    String getProvider();

    /**
     * 根据配置创建模型
     * @param config 模型配置
     * @return 模型
     */
    ChatModel create(AiModel config);
}
