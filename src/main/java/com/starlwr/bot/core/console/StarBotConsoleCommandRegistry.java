package com.starlwr.bot.core.console;

import com.starlwr.bot.core.console.command.StarBotConsoleCommand;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 终端命令注册表
 */
@Slf4j
@Service
public class StarBotConsoleCommandRegistry {
    /**
     * 命令名称与别名格式
     */
    private static final Pattern COMMAND_NAME_PATTERN = Pattern.compile("[\\p{L}\\p{N}_.-]+|\\?");

    /**
     * 应用容器
     */
    private final ApplicationContext applicationContext;

    /**
     * 终端命令列表
     */
    @Getter
    private List<StarBotConsoleCommand> commands = List.of();

    @Autowired
    public StarBotConsoleCommandRegistry(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    /**
     * 加载命令
     */
    @Order(0)
    @EventListener(ContextRefreshedEvent.class)
    public void onContextRefreshedEvent() {
        log.info("开始注册终端命令");
        Map<String, StarBotConsoleCommand> unique = new LinkedHashMap<>();
        for (StarBotConsoleCommand command : applicationContext.getBeansOfType(StarBotConsoleCommand.class).values()) {
            try {
                String id = command.getId();
                if (StringUtils.isBlank(id)) {
                    log.error("终端命令 ID 为空，跳过注册当前终端命令：{}", command.getClass().getName());
                    continue;
                }
                if (!isValidName(command.getName()) || !command.getAliases().stream().allMatch(StarBotConsoleCommandRegistry::isValidName)) {
                    log.error("终端命令名称或别名无效，跳过注册当前终端命令：{}", command.getClass().getName());
                    continue;
                }
                if (unique.putIfAbsent(id, command) != null) {
                    log.error("重复的终端命令 ID：{}，跳过注册当前终端命令：{}", id, command.getClass().getName());
                    continue;
                }
                log.info("已注册 {} 终端命令：{}", command.getName(), command.getId());
            } catch (Exception e) {
                log.error("注册终端命令失败，跳过注册当前终端命令：{}", command.getClass().getName(), e);
            }
        }
        commands = List.copyOf(unique.values());
        log.info("成功注册了 {} 个终端命令", commands.size());
    }

    /**
     * 查找命令
     * @param query 命令名称或别名
     * @return 匹配的终端命令列表
     */
    public List<StarBotConsoleCommand> find(String query) {
        String key = Strings.CS.removeStart(query, "/");
        return commands.stream()
                .filter(command -> command.getName().equalsIgnoreCase(key) || command.getAliases()
                        .stream()
                        .anyMatch(alias -> alias.equalsIgnoreCase(key)))
                .toList();
    }

    /**
     * 检查命令名称或别名是否有效
     * @param name 命令名称或别名
     * @return 是否有效
     */
    private static boolean isValidName(String name) {
        return name != null && COMMAND_NAME_PATTERN.matcher(name).matches();
    }
}
