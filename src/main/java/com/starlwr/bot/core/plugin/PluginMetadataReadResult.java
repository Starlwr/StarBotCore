package com.starlwr.bot.core.plugin;

import com.alibaba.fastjson2.JSONObject;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;

/**
 * 插件的元数据读取结果
 */
@Getter
@RequiredArgsConstructor
public class PluginMetadataReadResult {
    /**
     * 插件路径
     */
    private final Path file;

    /**
     * 插件元数据
     */
    private final StarBotPluginMeta pluginMeta;

    /**
     * 插件元数据读取错误
     */
    private final String pluginMetaError;

    /**
     * 配置元数据
     */
    private final JSONObject configuration;

    /**
     * 配置元数据诊断
     */
    private final JSONObject diagnostic;
}
