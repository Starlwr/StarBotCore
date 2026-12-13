package com.starlwr.bot.core.config.validation;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONObject;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 配置元数据解析器
 */
public class ConfigMetadataParser {
    /**
     * 单个元数据文件的大小上限
     */
    private static final int MAX_META_BYTES = 8 * 1024 * 1024;

    /**
     * 配置字段类型集合
     */
    private static final Set<String> TYPES = Set.of("string", "integer", "number", "duration", "boolean", "object", "map", "array", "any", "null");

    /**
     * 系统生成的字段元数据属性集合
     */
    private static final Set<String> GENERATED_FIELD_KEYS = Set.of("configPath", "default", "effectiveDefault", "suggestions",
            "suggestionConflict", "typeConflict", "conflicted", "springBindingConflict", "declarationIssue", "mapEntries");

    private ConfigMetadataParser() {
    }

    /**
     * 读取并校验配置元数据
     * @param input JSON 输入流
     * @param name JSON 文件名
     * @return 配置元数据
     */
    public static JSONObject readConfiguration(InputStream input, String name) throws IOException {
        JSONObject configuration = readJson(input, name);
        validateMeta(configuration);
        return configuration;
    }

    /**
     * 从输入流读取元数据 JSON
     * @param input JSON 输入流
     * @param name JSON 文件名
     * @return 元数据 JSON 对象
     */
    public static JSONObject readJson(InputStream input, String name) throws IOException {
        String metadata = ("plugin.json".equals(name) ? "插件元数据 " : "配置元数据 ") + name;
        try (input) {
            byte[] bytes = input.readNBytes(MAX_META_BYTES + 1);
            require(bytes.length <= MAX_META_BYTES, metadata + " 超过 8 MB");
            try {
                return JSON.parseObject(new String(bytes, StandardCharsets.UTF_8));
            } catch (JSONException | IllegalArgumentException e) {
                throw new IllegalArgumentException(metadata + " 中的 JSON 格式不正确");
            }
        }
    }

    /**
     * 校验插件的配置元数据
     * @param moduleMeta 插件配置元数据
     */
    private static void validateMeta(JSONObject moduleMeta) {
        // 检查模块名称、业务前缀和配置类声明
        require(moduleMeta != null, "配置元数据必须是 JSON 对象");
        moduleMeta.keySet().removeAll(Set.of("id", "source", "sourceFile", "disabledReason"));
        requireText(moduleMeta, "title");
        validatePath(moduleMeta.get("basePath"));
        if (moduleMeta.containsKey("configurationClass")) {
            requireText(moduleMeta, "configurationClass");
        }
        if (moduleMeta.containsKey("optionContributions")) {
            require(moduleMeta.get("optionContributions") instanceof JSONArray, "optionContributions 必须是数组");
            for (Object item : moduleMeta.getJSONArray("optionContributions")) {
                JSONObject addition = requireObject(item);
                validatePath(addition.get("path"));
                require(addition.get("options") instanceof JSONArray, "选项扩展必须提供 options 数组");
                for (Object choice : addition.getJSONArray("options")) {
                    require(requireObject(choice).containsKey("value"), "选项缺少 value");
                }
            }
        }

        // 检查可通过名称引用的条件
        JSONObject conditions = moduleMeta.containsKey("conditions") ? requireObject(moduleMeta.get("conditions")) : new JSONObject();
        for (String name : conditions.keySet()) {
            require(StringUtils.isNotBlank(name), "条件名称不能为空");
            validateCondition(requireObject(conditions.get(name)), 0);
        }

        // 检查分组标识和配置区域，将分组的重启设置应用到字段
        require(moduleMeta.get("groups") instanceof JSONArray, "groups 必须是数组");
        JSONArray groups = moduleMeta.getJSONArray("groups");
        Map<String, Integer> groupIndexes = new HashMap<>();
        for (int index = 0; index < groups.size(); index++) {
            JSONObject group = requireObject(groups.get(index));
            group.remove("configPath");
            requireText(group, "id");
            requireText(group, "title");
            String id = group.getString("id");
            Integer previous = groupIndexes.putIfAbsent(id, index);
            if (previous != null) {
                throw new IllegalArgumentException("第 %d 组「%s」和第 %d 组「%s」使用了相同的分组 ID「%s」，请为两个分组设置不同的 ID"
                        .formatted(previous + 1, groups.getJSONObject(previous).getString("title"), index + 1, group.getString("title"), id));
            }
            require(!group.containsKey("restartRequired") || group.get("restartRequired") instanceof Boolean, "restartRequired 必须是布尔值");
            require(!group.containsKey("target") || Set.of("starbot", "advanced").contains(group.getString("target")), "未知配置 target");
            group.putIfAbsent("path", new JSONArray());
            group.putIfAbsent("fields", new JSONArray());
            validatePath(group.get("path"));
            require(group.get("fields") instanceof JSONArray, "fields 必须是数组");
            for (Object itemField : group.getJSONArray("fields")) {
                JSONObject field = requireObject(itemField);
                require(!field.containsKey("target") || Set.of("starbot", "advanced").contains(field.getString("target")), "未知配置 target");
                boolean advanced = "advanced".equals(ConfigValueUtil.getString(field, "target", ConfigValueUtil.getString(group, "target", "starbot")));
                if (advanced) {
                    require(field.containsKey("suggestedValue"), "高级配置 " + field.getString("key") + " 必须声明 suggestedValue");
                    require(!field.containsKey("suggestedReason") || field.get("suggestedReason") == null || field.get("suggestedReason") instanceof String, "suggestedReason 必须是文本");
                }
                prepareField(field, group.getBooleanValue("restartRequired"), advanced, 0);
            }
            expandConditions(group, conditions, 0);
            validateFields(group.get("fields"), 0);
            validateActions(group);
        }
    }

    /**
     * 配置元数据不符合要求时抛出异常
     * @param valid 是否符合要求
     * @param message 不符合要求时的错误消息
     */
    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }

    /**
     * 检查指定属性是否是长度合适的非空文本
     * @param value 配置元数据对象
     * @param key 属性名
     */
    private static void requireText(JSONObject value, String key) {
        require(value.get(key) instanceof String text && StringUtils.isNotBlank(text) && text.length() <= 256, key + " 必须是非空文本且不超过 256 字符");
    }

    /**
     * 检查配置路径的各段名称和长度
     * @param value 元数据中的路径段列表
     */
    private static void validatePath(Object value) {
        require(value instanceof List<?> list && list.size() <= 32 && list.stream().allMatch(item -> item instanceof String text && !text.isEmpty()),
                "路径必须是最多 32 段的字符串数组");
    }

    /**
     * 检查并返回 JSON 对象
     * @param value 元数据节点
     * @return JSON 对象
     */
    private static JSONObject requireObject(Object value) {
        require(value instanceof JSONObject, "配置元数据节点必须是 JSON 对象");
        return (JSONObject) value;
    }

    /**
     * 检查条件的来源、比较方式和嵌套结构
     * @param condition 元数据中声明的条件
     * @param depth 当前嵌套层级
     */
    private static void validateCondition(JSONObject condition, int depth) {
        require(depth <= 32, "条件嵌套超过 32 层");
        for (String key : List.of("all", "any")) {
            if (condition.containsKey(key)) {
                require(condition.get(key) instanceof JSONArray, "组合条件必须是数组");
                for (Object item : condition.getJSONArray(key)) {
                    validateCondition(requireObject(item), depth + 1);
                }
                return;
            }
        }
        if (condition.containsKey("not")) {
            validateCondition(requireObject(condition.get("not")), depth + 1);
            return;
        }
        require(!condition.containsKey("scope") || Set.of("parent", "current", "document").contains(condition.getString("scope")), "未知作用域");
        validatePath(condition.get("path"));
        require(ConfigRules.OPERATORS.contains(condition.getString("op")), "未知条件比较符");
        if (Set.of("matches", "!matches").contains(condition.getString("op"))) {
            ConfigRules.validatePattern(condition.getString("value"));
        }
    }

    /**
     * 清理系统生成的属性并确定字段修改后是否需要重启
     * @param field 字段元数据
     * @param inherited 分组或父字段的重启要求
     * @param forced 父对象或框架桥接是否强制重启
     * @param depth 嵌套层级
     */
    private static void prepareField(JSONObject field, boolean inherited, boolean forced, int depth) {
        require(depth <= 32, "配置元数据嵌套超过 32 层");
        field.keySet().removeAll(GENERATED_FIELD_KEYS);
        require(!field.containsKey("restartRequired") || field.get("restartRequired") instanceof Boolean, "restartRequired 必须是布尔值");
        boolean restart = forced || field.containsKey("springKey") || (field.containsKey("restartRequired") ? field.getBooleanValue("restartRequired") : inherited);
        field.put("restartRequired", restart);
        JSONArray fields = field.getJSONArray("fields");
        if (fields != null) {
            for (Object item : fields) {
                JSONObject child = requireObject(item);
                require(!child.containsKey("target"), "嵌套字段不能切换配置 target");
                prepareField(child, restart, restart, depth + 1);
            }
        }
        for (String key : List.of("items", "values", "keyMeta")) {
            if (field.get(key) instanceof JSONObject child) {
                require(!child.containsKey("target"), "嵌套字段不能切换配置 target");
                prepareField(child, restart, restart, depth + 1);
            }
        }
    }

    /**
     * 将校验规则引用的条件名称替换为条件内容
     * @param value 元数据节点
     * @param conditions 模块命名条件
     * @param depth 遍历深度
     */
    private static void expandConditions(Object value, JSONObject conditions, int depth) {
        require(depth <= 96, "配置元数据嵌套过深");
        if (value instanceof JSONObject object) {
            for (String key : new ArrayList<>(object.keySet())) {
                Object item = object.get(key);
                if (Set.of("default", "suggestedValue", "suggestedReason", "options", "ui").contains(key)) {
                    continue;
                }
                if (Set.of("visibleWhen", "validateWhen", "requiredWhen", "when").contains(key) && item instanceof String name) {
                    require(conditions.containsKey(name), "命名条件不存在：" + name);
                    object.put(key, JSON.parseObject(conditions.getJSONObject(name).toJSONString()));
                } else {
                    expandConditions(item, conditions, depth + 1);
                }
            }
        } else if (value instanceof JSONArray array) {
            for (Object item : array) {
                expandConditions(item, conditions, depth + 1);
            }
        }
    }

    /**
     * 校验字段列表及其嵌套层级
     * @param value 字段元数据列表
     * @param depth 当前嵌套层级
     */
    private static void validateFields(Object value, int depth) {
        require(value instanceof JSONArray, "fields 必须是数组");
        Set<String> keys = new HashSet<>();
        for (Object item : (JSONArray) value) {
            JSONObject field = requireObject(item);
            requireText(field, "key");
            require(keys.add(field.getString("key")), "同一对象内字段 key 重复");
            validateField(field, depth + 1);
        }
    }

    /**
     * 检查分组内的按钮配置
     * @param group 配置分组
     */
    private static void validateActions(JSONObject group) {
        // 检查动作列表以及同组动作的唯一标识
        if (!group.containsKey("actions")) {
            return;
        }
        require(group.get("actions") instanceof JSONArray, "actions 必须是数组");
        Set<String> actionIds = new HashSet<>();
        for (Object item : group.getJSONArray("actions")) {
            JSONObject action = requireObject(item);
            requireText(action, "id");
            require(actionIds.add(action.getString("id")), "同一配置分组中动作 id 重复");
            requireText(action, "label");

            // 检查处理器声明，只能填写类名或 Spring Bean 名称
            boolean bean = action.containsKey("handlerBean");
            require(bean != action.containsKey("handler"), "动作必须且只能声明 handler 或 handlerBean");
            requireText(action, bean ? "handlerBean" : "handler");

            // 检查动作的执行方式和确认提示
            require(!action.containsKey("synchronous") || action.get("synchronous") instanceof Boolean, "synchronous 必须是布尔值");
            if (action.containsKey("confirmation")) {
                requireText(action, "confirmation");
            }

            // 检查各动作参数的读取路径和 Spring 属性转换设置
            if (action.containsKey("parameters")) {
                JSONObject parameters = requireObject(action.get("parameters"));
                for (String name : parameters.keySet()) {
                    require(StringUtils.isNotBlank(name) && name.length() <= 256, "动作参数名必须是非空文本且不超过 256 字符");
                    JSONObject selector = requireObject(parameters.get(name));
                    if (selector.containsKey("springProperties")) {
                        require(Boolean.TRUE.equals(selector.get("springProperties")), "springProperties 必须为 true");
                        require(!selector.containsKey("path"), "springProperties 与 path 只能声明一个");
                    } else {
                        require(selector.containsKey("path"), "动作参数必须声明 path 或 springProperties");
                        validatePath(selector.get("path"));
                        require(CollectionUtils.isNotEmpty(selector.getJSONArray("path")), "动作参数不能选择整个配置文档");
                    }
                    if (selector.containsKey("keyPrefix")) {
                        requireText(selector, "keyPrefix");
                    }
                    if (selector.containsKey("keys")) {
                        require(selector.getBooleanValue("springProperties"), "keys 只支持 Spring 属性参数");
                        require(!selector.containsKey("keyPrefix"), "keys 与 keyPrefix 只能声明一个");
                        require(selector.get("keys") instanceof JSONArray keys && CollectionUtils.isNotEmpty(keys)
                                        && keys.stream().allMatch(key -> key instanceof String text && StringUtils.isNotBlank(text))
                                        && new HashSet<>(keys).size() == keys.size(),
                                "keys 必须是非空且无重复的配置键名数组");
                    }
                }
            }

            // 检查动作的显示及执行条件
            if (action.containsKey("visibleWhen")) {
                validateCondition(requireObject(action.get("visibleWhen")), 0);
            }
        }
    }

    /**
     * 检查字段类型、子字段、选项和校验规则
     * @param field 字段元数据
     * @param depth 当前嵌套层级
     */
    private static void validateField(JSONObject field, int depth) {
        // 检查字段层数、重启设置和 Spring 属性键
        require(depth <= 32, "配置元数据嵌套超过 32 层");
        require(!field.containsKey("restartRequired") || field.get("restartRequired") instanceof Boolean, "restartRequired 必须是布尔值");
        if (field.containsKey("springKey")) {
            requireText(field, "springKey");
        }

        // 校验字段类型，并递归检查对象和集合的子结构
        List<?> types = field.get("type") instanceof List<?> list ? list : Collections.singletonList(field.get("type"));
        require(CollectionUtils.isNotEmpty(types) && types.stream().allMatch(type -> type instanceof String name && TYPES.contains(name)), "未知字段类型");
        if (field.get("ui") instanceof JSONObject ui) {
            for (String key : List.of("confirmOnEnable", "confirmOnDisable")) {
                if (ui.containsKey(key)) {
                    require("boolean".equals(field.get("type")), key + " 只支持 boolean 字段");
                    requireText(ui, key);
                }
            }
        }
        if (field.containsKey("emptyAsNull")) {
            require(field.get("emptyAsNull") instanceof Boolean, "emptyAsNull 必须是布尔值");
            if (field.getBooleanValue("emptyAsNull")) {
                require(types.contains("string") && field.getBooleanValue("nullable"), "emptyAsNull 只支持允许为空值的文本字段");
                JSONObject ui = field.getJSONObject("ui");
                require(ui == null || !ui.getBooleanValue("emptyAsDefault"), "emptyAsNull 和 emptyAsDefault 不能同时启用");
            }
        }
        if (types.contains("object")) {
            validateFields(field.get("fields"), depth);
        }
        if (types.contains("array")) {
            validateField(requireObject(field.get("items")), depth + 1);
        }
        if (types.contains("map")) {
            validateField(requireObject(field.get("values")), depth + 1);
            if (field.containsKey("keyMeta")) {
                JSONObject keyMeta = field.getJSONObject("keyMeta");
                if (!keyMeta.containsKey("type")) {
                    keyMeta.put("type", "string");
                }
                validateField(keyMeta, depth + 1);
            }
        }

        // 检查显示、必填和校验条件
        for (String key : List.of("visibleWhen", "requiredWhen", "validateWhen")) {
            if (field.containsKey(key)) {
                validateCondition(requireObject(field.get(key)), depth + 1);
            }
        }

        // 检查动态选项来源和固定选项清单
        if (field.containsKey("optionsFrom")) {
            JSONObject options = requireObject(field.get("optionsFrom"));
            require(!options.containsKey("scope") || Set.of("parent", "current", "document").contains(options.getString("scope")), "未知作用域");
            validatePath(options.get("path"));
            require(Set.of("keys", "values").contains(options.getString("source")), "动态选项 source 只支持 keys 或 values");
        }
        if (field.containsKey("options")) {
            require(field.get("options") instanceof JSONArray, "options 必须是数组");
            for (Object option : field.getJSONArray("options")) {
                require(requireObject(option).containsKey("value"), "选项缺少 value");
            }
        }

        // 检查格式名称和数值上下限
        if (field.containsKey("format")) {
            require(ConfigRules.FORMATS.contains(field.getString("format")), "未知 format");
        }
        for (String key : List.of("minimum", "maximum")) {
            require(!field.containsKey(key) || field.get(key) instanceof Number, key + " 必须是数字");
        }

        // 检查每条规则的参数、取值来源和正则表达式
        if (field.containsKey("validators")) {
            require(field.get("validators") instanceof JSONArray, "validators 必须是数组");
            for (Object item : field.getJSONArray("validators")) {
                JSONObject rule = requireObject(item);
                require(ConfigRules.RULES.contains(rule.getString("rule")), "未知校验规则");
                validateRule(rule);
                require(!rule.containsKey("scope") || Set.of("parent", "current", "document").contains(rule.getString("scope")), "未知作用域");
                if (rule.containsKey("path")) {
                    validatePath(rule.get("path"));
                }
                if (rule.containsKey("when")) {
                    validateCondition(requireObject(rule.get("when")), depth + 1);
                }
                if (Set.of("pattern", "keyPattern").contains(rule.getString("rule"))) {
                    ConfigRules.validatePattern(rule.getString("value"));
                }
                if ("compare".equals(rule.getString("rule"))) {
                    require(ConfigRules.OPERATORS.contains(rule.getString("op")), "未知校验比较符");
                }
            }
        }
    }

    /**
     * 检查规则参数是否齐全、类型是否正确
     * @param rule 元数据中声明的校验规则
     */
    private static void validateRule(JSONObject rule) {
        // 检查数值范围和文本匹配规则所需的参数
        String name = rule.getString("rule");
        if (Set.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf", "minLength", "maxLength", "length", "minItems", "maxItems", "minKeys", "maxKeys").contains(name)) {
            require(rule.get("value") instanceof Number, "数值规则缺少数字 value");
        }
        if ("range".equals(name)) {
            require(rule.get("min") instanceof Number && rule.get("max") instanceof Number, "range 需要数字 min 和 max");
        }
        if (Set.of("pattern", "keyPattern", "format").contains(name)) {
            require(rule.get("value") instanceof String, name + " 需要文本 value");
        }
        if ("format".equals(name)) {
            require(ConfigRules.FORMATS.contains(rule.getString("value")), "未知 format 规则");
        }

        // 检查选项、对象键和多个字段联动时使用的路径
        if ("enum".equals(name)) {
            require(rule.get("values") instanceof JSONArray, "enum 需要 values 数组");
        }
        if (Set.of("requiredKeys", "allowedKeys").contains(name)) {
            validatePath(rule.get("keys"));
        }
        if (Set.of("atLeastOne", "exactlyOne", "allOrNone", "mutuallyExclusive").contains(name)) {
            require(rule.get("paths") instanceof JSONArray, name + " 需要 paths 数组");
            for (Object item : rule.getJSONArray("paths")) {
                validatePath(item);
            }
        }

        // 检查集合元素及匹配次数规则
        if (Set.of("contains", "minContains", "maxContains").contains(name)) {
            require(rule.containsKey("value"), name + " 需要 value");
        }
        if (Set.of("minContains", "maxContains").contains(name)) {
            require(rule.get("count") instanceof Number, name + " 需要 count");
        }

        // 检查条件规则和时长范围
        if (Set.of("requiredWhen", "forbiddenWhen", "nonEmptyOnlyWhen").contains(name)) {
            require(rule.get("when") instanceof JSONObject, name + " 需要 when 条件");
        }
        if ("durationRange".equals(name)) {
            Duration minimum = ConfigValueUtil.parseDuration(rule.get("min"));
            Duration maximum = ConfigValueUtil.parseDuration(rule.get("max"));
            require(minimum != null && maximum != null && minimum.compareTo(maximum) <= 0, "durationRange 需要合法的 min 和 max，且 min 不得大于 max");
        }

        // 检查哪些字段会触发校验，以及触发后哪些字段必填
        if ("dependentRequired".equals(name)) {
            require(rule.get("dependencies") instanceof JSONArray, "dependentRequired 需要 dependencies 数组");
            for (Object item : rule.getJSONArray("dependencies")) {
                JSONObject dependency = requireObject(item);
                validatePath(dependency.get("when"));
                require(dependency.get("require") instanceof JSONArray, "依赖规则 require 必须是路径数组");
                for (Object required : dependency.getJSONArray("require")) {
                    validatePath(required);
                }
            }
        }
    }
}
