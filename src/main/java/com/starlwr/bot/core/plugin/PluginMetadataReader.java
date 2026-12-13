package com.starlwr.bot.core.plugin;

import com.alibaba.fastjson2.JSONObject;
import com.starlwr.bot.core.config.validation.ConfigMetadataParser;
import com.starlwr.bot.core.config.validation.ConfigValueUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 插件元数据读取器
 */
@Slf4j
public class PluginMetadataReader {
    private PluginMetadataReader() {
    }

    /**
     * 从已打开的插件读取插件描述和配置元数据
     * @param file 插件路径
     * @param jar 已打开的插件
     * @return 插件元数据读取结果
     */
    public static PluginMetadataReadResult read(Path file, JarFile jar) {
        JarEntry descriptorEntry = jar.getJarEntry("plugin.json");
        JarEntry configEntry = jar.getJarEntry("config/config.json");
        if (descriptorEntry == null) {
            return descriptorFailure(file, configEntry, "缺少插件元数据 plugin.json", "缺少插件元数据 plugin.json，已跳过加载配置元数据", false);
        }

        // 读取插件描述并记录解析错误
        JSONObject descriptor;
        try {
            descriptor = ConfigMetadataParser.readJson(jar.getInputStream(descriptorEntry), descriptorEntry.getName());
        } catch (IllegalArgumentException e) {
            return descriptorFailure(file, configEntry, e.getMessage(), "已跳过加载配置元数据：" + e.getMessage(), true);
        } catch (IOException e) {
            String reason = "无法读取插件元数据 plugin.json";
            return descriptorFailure(file, configEntry, reason, "已跳过加载配置元数据：" + reason, true);
        }

        // 检查插件标识并转换为插件元数据
        if (descriptor == null || !(descriptor.get("groupId") instanceof String groupId) || StringUtils.isBlank(groupId)
                || !(descriptor.get("artifactId") instanceof String artifactId) || StringUtils.isBlank(artifactId)) {
            return descriptorFailure(file, configEntry, "插件标识不完整", "插件标识不完整，已跳过加载配置元数据", false);
        }

        StarBotPluginMeta pluginMeta;
        try {
            pluginMeta = descriptor.toJavaObject(StarBotPluginMeta.class);
        } catch (RuntimeException e) {
            String reason = "插件元数据 plugin.json 格式异常";
            return descriptorFailure(file, configEntry, reason, "已跳过加载配置元数据：" + reason, true);
        }

        // 读取并校验插件声明的配置元数据
        if (configEntry == null) {
            return new PluginMetadataReadResult(file, pluginMeta, null, null, null);
        }
        String pluginName = ConfigValueUtil.getString(descriptor, "name", pluginMeta.getId());
        return readConfiguration(file, jar, configEntry, pluginMeta, pluginName);
    }

    /**
     * 记录插件元数据读取失败及相关的配置元数据诊断
     * @param file 插件路径
     * @param configEntry 配置元数据条目
     * @param reason 插件元数据读取错误
     * @param message 配置元数据诊断消息
     * @param blocking 是否为影响配置声明的错误
     * @return 插件元数据读取结果
     */
    private static PluginMetadataReadResult descriptorFailure(Path file, JarEntry configEntry, String reason, String message, boolean blocking) {
        JSONObject issue = configEntry == null ? null : diagnostic(file.getFileName().toString(), message, blocking);
        return new PluginMetadataReadResult(file, null, reason, null, issue);
    }

    /**
     * 读取并校验插件的配置元数据，记录所属插件
     * @param file 插件路径
     * @param jar 已打开的插件
     * @param entry 配置元数据条目
     * @param pluginMeta 插件元数据
     * @param pluginName 插件名称
     * @return 插件元数据读取结果
     */
    private static PluginMetadataReadResult readConfiguration(Path file, JarFile jar, JarEntry entry, StarBotPluginMeta pluginMeta,
                                                              String pluginName) {
        String fileName = file.getFileName().toString();
        String source = pluginName + "（" + fileName + "）";
        JSONObject issue;
        try {
            JSONObject configuration = ConfigMetadataParser.readConfiguration(jar.getInputStream(entry), entry.getName());
            configuration.put("id", pluginMeta.getId());
            configuration.put("source", pluginName);
            configuration.put("sourceFile", fileName);
            return new PluginMetadataReadResult(file, pluginMeta, null, configuration, null);
        } catch (IllegalArgumentException e) {
            issue = diagnostic(source, "已跳过加载配置元数据：" + e.getMessage(), true);
        } catch (IOException e) {
            issue = diagnostic(source, "无法读取配置元数据 " + entry.getName(), true);
        } catch (RuntimeException e) {
            log.warn("加载插件 {} 的配置元数据时发生异常", source, e);
            issue = diagnostic(source, "加载配置元数据时发生异常，请查看 StarBot 控制台", true);
        }
        return new PluginMetadataReadResult(file, pluginMeta, null, null, issue);
    }

    /**
     * 创建配置元数据读取诊断
     * @param source 声明来源
     * @param message 诊断消息
     * @param blocking 是否为影响配置声明的错误
     * @return 配置元数据诊断
     */
    private static JSONObject diagnostic(String source, String message, boolean blocking) {
        return JSONObject.of("severity", "error", "path", List.of(), "source", source, "message", message, "blocking", blocking);
    }
}
