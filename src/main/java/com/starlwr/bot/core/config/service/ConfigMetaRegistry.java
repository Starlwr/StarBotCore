package com.starlwr.bot.core.config.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.starlwr.bot.core.config.validation.ConfigMetadataParser;
import com.starlwr.bot.core.config.validation.ConfigRules;
import com.starlwr.bot.core.config.validation.ConfigValueUtil;
import com.starlwr.bot.core.plugin.PluginMetadataReadResult;
import com.starlwr.bot.core.plugin.StarBotPluginPreparation.PluginFailure;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * 配置元数据注册表
 */
@Slf4j
public class ConfigMetaRegistry {
    /**
     * Core 内置配置元数据
     */
    private static JSONObject coreMeta;

    /**
     * 模块配置元数据列表
     */
    private final List<JSONObject> meta = new ArrayList<>();

    /**
     * 插件路径与配置停用原因映射
     */
    @Getter
    private final Map<Path, String> disabledPlugins;

    /**
     * 配置元数据问题列表
     */
    private final List<JSONObject> diagnostics = new ArrayList<>();

    /**
     * 插件失败状态映射
     */
    private final Map<Path, PluginFailure> pluginFailures;

    /**
     * 配置前缀与配置类名称映射
     */
    private final Map<String, String> configurationClasses = new LinkedHashMap<>();

    /**
     * 配置类声明冲突的前缀集合
     */
    private final Set<String> configurationClassConflicts = new LinkedHashSet<>();

    /**
     * 配置字段声明列表
     */
    private final List<Declaration> declarations = new ArrayList<>();

    /**
     * 主字段元数据映射
     */
    private final Map<List<Object>, Declaration> editors = new LinkedHashMap<>();

    /**
     * 配置字段声明映射
     */
    private final Map<List<Object>, List<Declaration>> entries = new LinkedHashMap<>();

    /**
     * 生效的 Spring 属性映射
     */
    private final Map<String, List<String>> springBindings = new LinkedHashMap<>();

    /**
     * 停用插件声明的高级配置键集合
     */
    private final Set<String> disabledAdvancedKeys = new LinkedHashSet<>();

    /**
     * 配置建议映射
     */
    private final Map<List<Object>, JSONArray> suggestionDefinitions = new LinkedHashMap<>();

    /**
     * 共享配置声明来源映射
     */
    private final Map<List<Object>, JSONArray> participants = new LinkedHashMap<>();

    /**
     * 建议值冲突路径集合
     */
    private final Set<List<Object>> suggestionConflicts = new LinkedHashSet<>();

    /**
     * 配置类型冲突路径集合
     */
    private final Set<List<Object>> typeConflicts = new LinkedHashSet<>();

    /**
     * 配置字段声明
     */
    @Getter
    @RequiredArgsConstructor
    public static class Declaration {
        /**
         * 字段元数据
         */
        private final JSONObject field;

        /**
         * 配置路径列表
         */
        private final List<Object> path;

        /**
         * 同组字段列表
         */
        private final JSONArray siblings;

        /**
         * 所在模块 ID
         */
        private final String tab;

        /**
         * 所在分组 ID
         */
        private final String group;

        /**
         * 声明来源
         */
        private final String source;

    }

    public ConfigMetaRegistry(List<PluginMetadataReadResult> plugins, Map<Path, String> disabledPlugins, Map<Path, PluginFailure> pluginFailures) throws IOException {
        this.disabledPlugins = Map.copyOf(disabledPlugins);
        this.pluginFailures = pluginFailures;
        // 加载 Core 和插件的配置元数据
        meta.add((JSONObject) copyMetadata(loadCoreMeta()));
        List<JSONObject> pluginMetaList = loadPluginMeta(plugins);

        // 根据配置前缀排列插件的配置元数据，再添加自定义配置页
        pluginMetaList.sort((a, b) -> {
            JSONArray aPath = a.getJSONArray("basePath");
            JSONArray bPath = b.getJSONArray("basePath");
            for (int i = 0; i < Math.min(aPath.size(), bPath.size()); i++) {
                int result = aPath.getString(i).compareTo(bPath.getString(i));
                if (result != 0) {
                    return result;
                }
            }
            int result = Integer.compare(aPath.size(), bPath.size());
            return result == 0 ? a.getString("id").compareTo(b.getString("id")) : result;
        });
        meta.addAll(pluginMetaList);
        meta.add(JSONObject.of("id", "custom", "title", "自定义", "description", "添加和编辑其他页面中未列出的配置项",
                "basePath", new JSONArray(), "groups", new JSONArray()));

        registerConfigurationClasses();

        // 先登记容器，再登记通过方括号引用容器条目的字段
        registerFields(false);
        registerFields(true);
        Set<List<Object>> conflictingSpringPaths = registerSpringBindings();

        // 合并插件追加的下拉选项，将结果更新到各个页面
        List<JSONObject> contributors = new ArrayList<>(meta);
        for (JSONObject contributor : contributors) {
            if (contributor.containsKey("disabledReason")) {
                continue;
            }
            JSONArray additions = contributor.getJSONArray("optionContributions");
            if (additions == null) {
                continue;
            }
            for (Object item : additions) {
                JSONObject addition = (JSONObject) item;
                List<Object> path = new ArrayList<>(addition.getJSONArray("path"));
                Declaration editor = editors.get(path);
                JSONObject target = editor == null ? getOptionTemplate(path) : editor.field;
                if (target == null) {
                    addDiagnostic("warning", List.of(), ConfigValueUtil.getString(contributor, "sourceFile", contributor.getString("title")),
                            "选项扩展的目标字段 " + StringUtils.join(path, '.') + " 不存在", false);
                    continue;
                }
                JSONArray options = target.getJSONArray("options");
                if (options == null) {
                    options = new JSONArray();
                    target.put("options", options);
                }
                for (Object option : addition.getJSONArray("options")) {
                    JSONObject choice = (JSONObject) option;
                    if (options.stream().noneMatch(existing -> ConfigValueUtil.isEqual(((JSONObject) existing).get("value"), choice.get("value")))) {
                        options.add(JSON.parseObject(JSON.toJSONString(choice, JSONWriter.Feature.WriteNulls)));
                    }
                }
                for (Declaration declaration : declarations) {
                    if (declaration.path.equals(path)) {
                        declaration.field.put("options", JSON.parseArray(JSON.toJSONString(options, JSONWriter.Feature.WriteNulls)));
                    }
                }
            }
        }

        // 汇总插件对类型、取值范围和建议值的不同要求
        for (Map.Entry<List<Object>, List<Declaration>> entry : entries.entrySet()) {
            List<Object> path = entry.getKey();
            List<JSONObject> fields = entry.getValue().stream().map(Declaration::getField).toList();
            boolean typeConflict = fields.stream().anyMatch(field -> field.getBooleanValue("typeConflict"));
            if (fields.size() > 1 && !participants.containsKey(path)) {
                addDeclarationDiagnostic("业务配置路径重复声明", "这些配置项使用了同一个配置路径，请由一个模块负责声明，或为不同配置项使用各自的路径",
                        entry.getValue().stream().map(declaration -> diagnosticSource(declaration, false)).toList(), true);
            } else if (!typeConflict) {
                checkConstraints(entry.getValue());
            }

            // 标记元数据声明错误，仅在字段类型不一致且声明无误时允许用户选择配置值
            JSONArray suggestions = suggestionDefinitions.get(path);
            boolean springBindingConflict = conflictingSpringPaths.contains(path);
            JSONObject issue = diagnostics.stream().filter(item -> item.getBooleanValue("blocking") && affectsPath(item, path)).findFirst().orElse(null);
            if (issue != null) {
                fields.forEach(field -> {
                    field.put("conflicted", true);
                    if (springBindingConflict) {
                        field.put("springBindingConflict", true);
                    } else if (issue.containsKey("title")) {
                        field.put("declarationIssue", issue.getString("title"));
                    }
                    field.remove("typeConflict");
                });
                continue;
            }
            if (typeConflict) {
                typeConflicts.add(path);
                fields.forEach(field -> {
                    field.put("conflicted", true);
                    field.put("typeConflict", true);
                    field.put("suggestionConflict", true);
                });
                continue;
            }

            // 比较各插件的建议值，建议值一致时作为默认值
            if (CollectionUtils.isEmpty(suggestions)) {
                continue;
            }
            Object first = suggestions.getJSONObject(0).get("value");
            if (suggestions.stream().anyMatch(item -> !ConfigValueUtil.isEqual(first, ((JSONObject) item).get("value")))) {
                suggestionConflicts.add(path);
                fields.forEach(field -> field.put("suggestionConflict", true));
            } else if (first != null) {
                fields.forEach(field -> field.put("effectiveDefault", first));
            }
        }

        // 同一配置在各插件的页面上使用同一份建议清单
        for (Map.Entry<List<Object>, List<Declaration>> entry : entries.entrySet()) {
            JSONArray candidates = suggestionDefinitions.get(entry.getKey());
            if (candidates != null) {
                entry.getValue().forEach(declaration -> declaration.field.put("suggestions", candidates));
            }
        }

        // 父对象有类型冲突时，用户只需选择整个对象
        Set<List<Object>> typePaths = new LinkedHashSet<>(typeConflicts);
        typeConflicts.removeIf(path -> typePaths.stream().anyMatch(parent -> parent.size() < path.size()
                && parent.equals(path.subList(0, parent.size()))));
        suggestionConflicts.removeIf(path -> typeConflicts.stream().anyMatch(parent -> parent.size() < path.size()
                && parent.equals(path.subList(0, parent.size()))));
    }

    /**
     * 获取没有冲突且可直接使用的高级配置建议值
     * @return 建议值一致的高级配置默认值
     */
    public Map<String, Object> getAdvancedDefaults() {
        JSONObject defaults = new JSONObject();
        for (Declaration declaration : editors.values()) {
            if (declaration.path.size() < 2 || !"advanced".equals(declaration.path.get(0))
                    || declaration.field.getBooleanValue("conflicted") || hasSelectionConflict(declaration.path) || !declaration.field.containsKey("effectiveDefault")) {
                continue;
            }
            JSONObject parent = defaults;
            for (int index = 1; index < declaration.path.size() - 1; index++) {
                String key = declaration.path.get(index).toString();
                if (!(parent.get(key) instanceof JSONObject)) {
                    parent.put(key, new JSONObject());
                }
                parent = parent.getJSONObject(key);
            }
            parent.put(declaration.path.get(declaration.path.size() - 1).toString(),
                    JSON.parse(JSON.toJSONString(declaration.field.get("effectiveDefault"), JSONWriter.Feature.WriteNulls)));
        }
        return defaults;
    }

    /**
     * 获取各业务配置前缀对应的配置类名称
     * @return 配置前缀到 DTO 完整类名的映射
     */
    public Map<String, String> getConfigurationClasses() {
        return Collections.unmodifiableMap(configurationClasses);
    }

    /**
     * 检查是否存在同一个配置前缀声明了不同配置类
     * @return 是否存在配置类声明冲突
     */
    public boolean hasConfigurationClassConflicts() {
        return CollectionUtils.isNotEmpty(configurationClassConflicts);
    }

    /**
     * 检查指定前缀是否声明了不同配置类
     * @param prefix 配置前缀
     * @return 是否存在配置类声明冲突
     */
    public boolean hasConfigurationClassConflict(String prefix) {
        return configurationClassConflicts.contains(prefix);
    }

    /**
     * 记录无法加载配置类的问题
     * @param prefix 配置前缀
     * @param className 配置类完整名称
     */
    public void configurationError(String prefix, String className) {
        meta.stream().filter(module -> !module.containsKey("disabledReason") && className.equals(module.getString("configurationClass"))
                        && prefix.equals(StringUtils.join(module.getJSONArray("basePath"), '.')))
                .map(module -> ConfigValueUtil.getString(module, "sourceFile", module.getString("title"))).distinct()
                .forEach(source -> addDiagnostic("warning", List.of(), source, "配置类无法加载，页面仍可继续编辑配置", false));
    }

    /**
     * 获取可以实时更新的业务配置路径
     * @return 可实时更新的配置路径，每一段对应一个 JSON 键名
     */
    public List<List<String>> getRuntimePaths() {
        List<List<String>> paths = new ArrayList<>();
        for (Declaration declaration : editors.values()) {
            if (CollectionUtils.isNotEmpty(declaration.path) && "starbot".equals(declaration.path.get(0))
                    && !"object".equals(declaration.field.getString("type"))
                    && !declaration.field.getBooleanValue("restartRequired") && !declaration.field.containsKey("springKey")) {
                paths.add(declaration.path.stream().map(Object::toString).toList());
            }
        }
        return paths;
    }

    /**
     * 获取需要整体保存的 Map 配置路径
     * @return 配置路径
     */
    public Set<List<String>> getMapPaths() {
        Set<List<String>> paths = new HashSet<>();
        for (Declaration declaration : editors.values()) {
            if ("map".equals(declaration.field.get("type"))
                    && !declaration.field.getBooleanValue("conflicted") && !declaration.field.getBooleanValue("typeConflict")) {
                paths.add(declaration.path.stream().map(Object::toString).toList());
            }
        }
        return Set.copyOf(paths);
    }

    /**
     * 获取没有重复映射的 Spring 属性对应的业务配置路径
     * @return Spring 属性键到业务配置路径的映射
     */
    public Map<String, List<String>> getSpringBindings() {
        return Collections.unmodifiableMap(springBindings);
    }

    /**
     * 获取停用插件声明的高级配置键
     * @return 高级配置键集合
     */
    public Set<String> getDisabledAdvancedKeys() {
        return Set.copyOf(disabledAdvancedKeys);
    }

    /**
     * 获取供页面使用的配置元数据
     * @return 根据页面显示顺序排列的模块配置元数据列表
     */
    public List<JSONObject> getMeta() {
        return Collections.unmodifiableList(meta);
    }

    /**
     * 获取配置元数据和插件加载诊断
     * @return 诊断列表
     */
    public List<JSONObject> getDiagnostics() {
        List<JSONObject> issues = new ArrayList<>(diagnostics);
        pluginFailures.forEach((jar, failure) -> {
            JSONObject issue = diagnostic("warning", List.of(), jar.getFileName().toString(), "插件未加载，" + failure.getReason(), false);
            issue.put("phase", failure.getPhase());
            issues.add(issue);
        });
        return List.copyOf(issues);
    }

    /**
     * 获取各模块分别声明的字段
     * @return 配置声明
     */
    public List<Declaration> getDeclarations() {
        return Collections.unmodifiableList(declarations);
    }

    /**
     * 检查是否存在配置元数据错误
     * @return 是否存在元数据声明错误
     */
    public boolean hasMetaErrors() {
        return diagnostics.stream().anyMatch(item -> item.getBooleanValue("blocking"));
    }

    /**
     * 列出建议值或类型不一致的高级配置，并标记用户是否已提供值
     * @param document 文件或页面草稿
     * @return 各插件的建议及原因，以及用户已填写的值
     */
    public JSONArray getConflicts(Object document) {
        // 收集建议值不同或类型不同的配置
        JSONArray conflicts = new JSONArray();
        Set<List<Object>> paths = new LinkedHashSet<>(suggestionConflicts);
        paths.addAll(typeConflicts);
        for (List<Object> path : paths) {
            // 类型冲突使用通用编辑器，密码字段继续遮挡显示
            JSONObject field = editors.get(path).field;
            boolean typeConflict = typeConflicts.contains(path);
            if (typeConflict) {
                JSONObject editor = JSONObject.of("key", field.getString("key"),
                        "label", ConfigValueUtil.getString(field, "label", field.getString("key")),
                        "type", "any", "configPath", new JSONArray(path), "restartRequired", true,
                        "suggestionConflict", true, "typeConflict", true, "suggestions", suggestionDefinitions.getOrDefault(path, new JSONArray()));
                if (entries.get(path).stream().map(Declaration::getField)
                        .anyMatch(item -> item.getJSONObject("ui") != null && "password".equals(item.getJSONObject("ui").getString("widget")))) {
                    editor.put("ui", JSONObject.of("widget", "password"));
                }
                field = editor;
            }

            // 检查用户是否已填写值，明确填写的 null 也算已选择
            Object value = ConfigValueUtil.getValue(document, path);
            JSONObject conflict = JSONObject.of("path", new JSONArray(path), "label", ConfigValueUtil.getString(field, "label", field.getString("key")),
                    "definitions", suggestionDefinitions.getOrDefault(path, new JSONArray()), "participants", participants.get(path),
                    "typeConflict", typeConflict, "resolved", value != ConfigValueUtil.UNSET, "field", field);
            if (value != ConfigValueUtil.UNSET) {
                conflict.put("value", value);
            }
            conflicts.add(conflict);
        }
        return conflicts;
    }

    /**
     * 检查是否存在建议值或类型不一致且未填写的高级配置
     * @param document 文件或草稿
     * @return 是否还有需要用户选值或自行填写的配置
     */
    public boolean hasUnresolvedConflicts(Object document) {
        return hasUnresolvedConflicts(document, path -> true);
    }

    /**
     * 检查指定范围内是否存在建议值或类型不一致且未填写的高级配置
     * @param document 文件或草稿
     * @param pathFilter 判断当前配置路径是否需要检查
     * @return 指定范围内是否还有需要用户选值或自行填写的配置
     */
    public boolean hasUnresolvedConflicts(Object document, Predicate<List<Object>> pathFilter) {
        return Stream.concat(suggestionConflicts.stream(), typeConflicts.stream())
                .anyMatch(path -> pathFilter.test(path) && ConfigValueUtil.getValue(document, path) == ConfigValueUtil.UNSET);
    }

    /**
     * 检查指定配置及其父子项的建议值或类型是否一致
     * @param path 当前配置路径
     * @return 是否涉及需要用户选值的配置，无论是否已选择
     */
    public boolean hasSelectionConflict(List<?> path) {
        return Stream.concat(suggestionConflicts.stream(), typeConflicts.stream()).anyMatch(conflict ->
                path.size() <= conflict.size() && path.equals(conflict.subList(0, path.size()))
                        || conflict.size() < path.size() && conflict.equals(path.subList(0, conflict.size())));
    }

    /**
     * 根据配置前缀登记配置类，记录同一前缀中的不同配置类
     */
    private void registerConfigurationClasses() {
        // 根据配置前缀收集声明了配置类的模块
        Map<String, List<JSONObject>> modulesByPrefix = new LinkedHashMap<>();
        for (JSONObject module : meta) {
            if (!module.containsKey("disabledReason") && module.containsKey("configurationClass")) {
                String prefix = StringUtils.join(module.getJSONArray("basePath"), '.');
                modulesByPrefix.computeIfAbsent(prefix, ignored -> new ArrayList<>()).add(module);
            }
        }

        // 同一前缀只登记一种配置类，并列出冲突的全部来源
        modulesByPrefix.forEach((prefix, modules) -> {
            String className = modules.get(0).getString("configurationClass");
            if (modules.stream().allMatch(module -> className.equals(module.getString("configurationClass")))) {
                configurationClasses.put(prefix, className);
                return;
            }
            configurationClassConflicts.add(prefix);
            List<JSONObject> sources = modules.stream().map(module -> JSONObject.of(
                    "source", module.getString("title") + "（" + module.getString("id") + "）",
                    "sourceFile", ConfigValueUtil.getString(module, "sourceFile", module.getString("title")),
                    "path", module.getJSONArray("basePath"),
                    "configurationClass", module.getString("configurationClass"))).toList();
            addDeclarationDiagnostic("同一配置前缀声明了不同配置类",
                    "同一个配置前缀只能使用一个配置类，请将下列模块的配置类统一，或为不同配置类使用各自的配置前缀",
                    sources, true);
            log.error("配置前缀 {} 声明了不同配置类：{}", prefix,
                    sources.stream().map(source -> source.getString("source") + " - 配置类 " + source.getString("configurationClass")).toList());
        });
    }

    /**
     * 读取 Core 内置的配置元数据
     * @return Core 的配置元数据
     */
    private static synchronized JSONObject loadCoreMeta() throws IOException {
        if (coreMeta != null) {
            return coreMeta;
        }

        String classPath = ConfigMetaRegistry.class.getName().replace('.', '/') + ".class";
        URL location = Objects.requireNonNull(ConfigMetaRegistry.class.getResource("ConfigMetaRegistry.class"));
        String owner = location.toExternalForm();
        String name = "config/config.json";
        try (InputStream input = new URL(owner.substring(0, owner.length() - classPath.length()) + name).openStream()) {
            JSONObject configuration = ConfigMetadataParser.readConfiguration(input, name);
            configuration.put("id", "core");
            coreMeta = configuration;
            return coreMeta;
        } catch (IOException e) {
            throw new IOException("无法读取 StarBot 核心内置的配置元数据 " + name + "，请检查启动包完整性", e);
        } catch (IllegalArgumentException e) {
            throw new IOException("StarBot 核心内置的配置元数据 " + name + " 无效，请检查启动包完整性：" + e.getMessage(), e);
        }
    }

    /**
     * 汇总插件配置元数据和读取诊断
     * @param plugins 插件元数据读取结果
     * @return 配置元数据列表
     */
    private List<JSONObject> loadPluginMeta(List<PluginMetadataReadResult> plugins) {
        Map<String, JSONObject> pluginMetaById = new HashMap<>();
        for (PluginMetadataReadResult plugin : plugins) {
            Path file = plugin.getFile();
            String disabledReason = disabledPlugins.get(file);
            if (plugin.getDiagnostic() != null) {
                JSONObject issue = new JSONObject(plugin.getDiagnostic());
                if (disabledReason != null) {
                    issue.put("blocking", false);
                }
                diagnostics.add(issue);
            }
            if (plugin.getConfiguration() == null) {
                continue;
            }
            JSONObject configuration = (JSONObject) copyMetadata(plugin.getConfiguration());
            if (disabledReason != null) {
                configuration.put("disabledReason", disabledReason);
            }
            if (pluginMetaById.putIfAbsent(configuration.getString("id"), configuration) != null) {
                addDiagnostic("error", List.of(), file.getFileName().toString(), "插件标识与其他插件重复，已跳过加载配置元数据", false);
            }
        }
        return new ArrayList<>(pluginMetaById.values());
    }

    /**
     * 复制配置元数据
     * @param value 配置元数据节点
     * @return 节点副本
     */
    private static Object copyMetadata(Object value) {
        if (value instanceof JSONObject object) {
            JSONObject copy = new JSONObject(object.size());
            object.forEach((key, item) -> copy.put(key, copyMetadata(item)));
            return copy;
        }
        if (value instanceof JSONArray array) {
            JSONArray copy = new JSONArray(array.size());
            array.forEach(item -> copy.add(copyMetadata(item)));
            return copy;
        }
        return value;
    }

    /**
     * 根据包含 Map 条目通配符的路径查找选项字段
     * @param path 字段路径
     * @return 字段元数据，找不到时返回 null
     */
    private JSONObject getOptionTemplate(List<Object> path) {
        int wildcard = path.indexOf("*");
        if (wildcard < 1) {
            return null;
        }
        Declaration parent = editors.get(path.subList(0, wildcard));
        if (parent == null) {
            return null;
        }

        JSONObject field = parent.field;
        for (Object key : path.subList(wildcard, path.size())) {
            if (field == null) {
                return null;
            }
            if ("map".equals(field.getString("type")) && "*".equals(key)) {
                field = field.getJSONObject("values");
            } else if ("object".equals(field.getString("type")) && field.getJSONArray("fields") != null) {
                field = field.getJSONArray("fields").stream().map(JSONObject.class::cast)
                        .filter(child -> key.equals(child.getString("key"))).findFirst().orElse(null);
            } else {
                return null;
            }
        }
        return field;
    }

    /**
     * 根据配置路径注册各字段及其所在页面
     * @param bracketed 是否注册带方括号的高级字段
     */
    private void registerFields(boolean bracketed) {
        for (JSONObject moduleMeta : meta) {
            for (Object item : moduleMeta.getJSONArray("groups")) {
                JSONObject group = (JSONObject) item;
                List<Object> path = new ArrayList<>(moduleMeta.getJSONArray("basePath"));
                path.addAll(group.getJSONArray("path"));
                boolean advanced = "advanced".equals(group.getString("target"));
                group.put("configPath", advanced ? JSONArray.of("advanced") : new JSONArray(path));
                boolean disabled = moduleMeta.containsKey("disabledReason");
                for (Object itemField : group.getJSONArray("fields")) {
                    JSONObject field = (JSONObject) itemField;
                    boolean shared = "advanced".equals(ConfigValueUtil.getString(field, "target", advanced ? "advanced" : "starbot"));
                    if (disabled) {
                        if (shared && !bracketed) {
                            disabledAdvancedKeys.add(field.getString("key"));
                        }
                    } else if ((shared && field.getString("key").contains("[")) == bracketed) {
                        register(field, shared ? List.of("advanced") : path, group.getJSONArray("fields"), moduleMeta.getString("id"),
                                group.getString("id"), ConfigValueUtil.getString(moduleMeta, "source", moduleMeta.getString("title")), shared, true);
                    }
                }
            }
        }
    }

    /**
     * 登记 Spring 属性的业务映射，记录同一个属性对应的所有冲突声明
     * @return 存在 Spring 属性映射冲突的配置路径集合
     */
    private Set<List<Object>> registerSpringBindings() {
        // 根据 Spring 属性名归集业务字段和直接声明的高级配置项
        Map<String, List<Declaration>> bindings = new LinkedHashMap<>();
        for (Declaration declaration : editors.values()) {
            String key = declaration.field.getString("springKey");
            if (key == null && declaration.path.size() == 2 && "advanced".equals(declaration.path.get(0))) {
                key = declaration.path.get(1).toString();
            }
            if (key != null) {
                bindings.computeIfAbsent(key, ignored -> new ArrayList<>()).add(declaration);
            }
        }

        // 只登记唯一的业务映射，每个重复属性记录一条诊断
        Set<List<Object>> conflicts = new HashSet<>();
        for (Map.Entry<String, List<Declaration>> entry : bindings.entrySet()) {
            String key = entry.getKey();
            List<Declaration> sources = entry.getValue();
            Declaration first = sources.get(0);
            if (sources.size() == 1) {
                if (first.field.containsKey("springKey")) {
                    springBindings.put(key, first.path.stream().map(Object::toString).toList());
                }
                continue;
            }

            JSONArray related = new JSONArray();
            for (Declaration source : sources) {
                conflicts.add(source.path);
                related.add(diagnosticSource(source, false));
            }
            diagnostics.add(JSONObject.of("severity", "error", "path", first.path, "source", first.source, "blocking", true,
                    "message", "不同配置路径映射到相同 Spring 属性：" + key, "springKey", key, "sources", related));
            log.error("存在多个配置项注入同一个 Spring 属性 {}，已跳过注入该 Spring 属性：{}", key,
                    sources.stream().map(source -> source.source + "（" + StringUtils.join(source.path, '.') + "）").toList());
        }
        return conflicts;
    }

    /**
     * 判断诊断是否涉及当前配置路径
     * @param issue 配置元数据诊断
     * @param path 配置路径
     * @return 是否涉及当前路径
     */
    private static boolean affectsPath(JSONObject issue, List<Object> path) {
        JSONArray sources = issue.getJSONArray("sources");
        return issue.getJSONArray("path").equals(path) || sources != null
                && sources.stream().anyMatch(source -> ((JSONObject) source).getJSONArray("path").equals(path));
    }

    /**
     * 记录配置元数据问题
     * @param severity 诊断级别
     * @param path 配置路径
     * @param source 声明来源
     * @param message 诊断消息
     * @param blocking 是否为影响对应配置声明的错误
     */
    private void addDiagnostic(String severity, List<?> path, String source, String message, boolean blocking) {
        diagnostics.add(diagnostic(severity, path, source, message, blocking));
    }

    /**
     * 创建配置元数据诊断
     * @param severity 诊断级别
     * @param path 配置路径
     * @param source 声明来源
     * @param message 诊断消息
     * @param blocking 是否为影响对应配置声明的错误
     * @return 配置元数据诊断
     */
    private static JSONObject diagnostic(String severity, List<?> path, String source, String message, boolean blocking) {
        return JSONObject.of("severity", severity, "path", path, "source", source, "message", message, "blocking", blocking);
    }

    /**
     * 记录涉及多个配置字段的声明问题
     * @param title 问题标题
     * @param message 问题说明
     * @param sources 涉及的字段及其来源
     * @param blocking 是否为影响对应配置声明的错误
     */
    private void addDeclarationDiagnostic(String title, String message, List<JSONObject> sources, boolean blocking) {
        JSONObject first = sources.get(0);
        diagnostics.add(JSONObject.of("severity", blocking ? "error" : "warning", "path", first.get("path"),
                "source", first.get("source"), "title", title, "message", message, "blocking", blocking, "sources", sources));
    }

    /**
     * 取出诊断中需要展示的字段名称、类型和配置路径
     * @param declaration 配置字段声明
     * @param includeType 是否显示字段类型
     * @return 字段及其来源
     */
    private JSONObject diagnosticSource(Declaration declaration, boolean includeType) {
        String sourceFile = meta.stream().filter(module -> declaration.tab.equals(module.getString("id")))
                .map(module -> ConfigValueUtil.getString(module, "sourceFile", declaration.source))
                .findFirst().orElse(declaration.source);
        JSONObject source = JSONObject.of("source", declaration.source, "sourceFile", sourceFile, "path", declaration.path);
        if (includeType) {
            source.put("label", declaration.field.get("label"));
            source.put("type", declaration.field.get("type"));
        }
        return source;
    }

    /**
     * 登记字段及其页面位置，并继续登记对象的子字段
     * @param field 字段元数据
     * @param parent 父配置路径
     * @param siblings 同组字段
     * @param tab 模块标识
     * @param group 分组标识
     * @param source 声明来源
     * @param shared 是否为共享高级配置
     * @param validate 是否登记根校验声明
     */
    private void register(JSONObject field, List<Object> parent, JSONArray siblings, String tab, String group, String source, boolean shared, boolean validate) {
        // 确定字段路径，将交给 Spring 的配置标为重启生效
        List<Object> path = shared && parent.size() == 1 ? advancedPath(field) : List.copyOf(ConfigValueUtil.appendPath(parent, field.getString("key")));
        field.put("configPath", new JSONArray(path));
        if (field.containsKey("springKey") || shared) {
            field.put("restartRequired", true);
        }

        // 登记字段所在页面、校验规则和插件建议
        Declaration declaration = new Declaration(field, path, siblings, tab, group, source);
        if (validate) {
            declarations.add(declaration);
        }
        entries.computeIfAbsent(path, ignored -> new ArrayList<>()).add(declaration);
        if (shared) {
            participants.computeIfAbsent(path, ignored -> new JSONArray()).add(JSONObject.of("source", source, "module", tab, "type", field.get("type")));
        }
        if (shared && field.containsKey("suggestedValue")) {
            suggestionDefinitions.computeIfAbsent(path, ignored -> new JSONArray()).add(JSONObject.of("source", source, "module", tab, "type", field.get("type"),
                    "value", JSON.parse(JSON.toJSONString(ConfigValueUtil.normalizeString(field.get("suggestedValue"), field.get("type")),
                            JSONWriter.Feature.WriteNulls)),
                    "reason", StringUtils.defaultIfBlank(ConfigValueUtil.getString(field, "suggestedReason", ""), "插件未说明原因")));
        }

        // 检查重复字段能否合并，以及父子路径是否冲突
        Declaration previous = editors.putIfAbsent(path, declaration);
        if (previous != null) {
            if (shared && !isCompatible(previous.field, field)) {
                field.put("typeConflict", true);
                previous.field.put("typeConflict", true);
            }
        } else {
            for (Map.Entry<List<Object>, Declaration> entry : editors.entrySet()) {
                List<Object> existing = entry.getKey();
                if (existing.equals(path)) {
                    continue;
                }
                boolean existingParent = existing.size() < path.size() && existing.equals(path.subList(0, existing.size()));
                boolean currentParent = path.size() < existing.size() && path.equals(existing.subList(0, path.size()));
                JSONObject existingField = entry.getValue().field;
                if (existingParent && !allowsChild(existingField, path.get(existing.size()))
                        || currentParent && !allowsChild(field, existing.get(path.size()))) {
                    Declaration parentField = existingParent ? entry.getValue() : declaration;
                    Declaration childField = existingParent ? declaration : entry.getValue();
                    addDeclarationDiagnostic("配置路径的父项与子项冲突",
                            "第一个配置项已经声明了整个值，第二个配置项又在它下面声明了子项，请将子项移到其他路径，或把父项声明为包含该子项的对象",
                            List.of(diagnosticSource(parentField, true), diagnosticSource(childField, true)), true);
                }
            }
        }

        // 登记对象的子字段，校验时从整个对象开始
        if ("object".equals(field.getString("type"))) {
            for (Object child : field.getJSONArray("fields")) {
                register((JSONObject) child, path, field.getJSONArray("fields"), tab, group, source, shared, false);
            }
        }
    }

    /**
     * 将高级字段中的方括号键解析为已声明的 Map 条目路径
     * @param field 字段元数据
     * @return 字段的配置路径
     */
    private List<Object> advancedPath(JSONObject field) {
        String key = field.getString("key");
        int bracket = key.indexOf('[');
        if (bracket > 0 && bracket + 2 < key.length() && key.indexOf(']') == key.length() - 1
                && key.indexOf('[', bracket + 1) < 0) {
            String mapKey = key.substring(0, bracket);
            List<Object> path = List.of("advanced", mapKey);
            Declaration parent = editors.get(path);
            if (parent != null && "map".equals(parent.field.getString("type")) && !parent.field.getBooleanValue("typeConflict")) {
                String entryKey = key.substring(bracket + 1, key.length() - 1);
                for (Declaration declaration : entries.get(path)) {
                    JSONObject mapEntries = (JSONObject) declaration.field.computeIfAbsent("mapEntries", ignored -> new JSONObject());
                    mapEntries.putIfAbsent(entryKey, field);
                }
                return List.of("advanced", mapKey, entryKey);
            }
        }
        return List.of("advanced", key);
    }

    /**
     * 判断父字段是否允许单独声明指定子字段
     * @param field 父字段的配置元数据
     * @param child 子字段的键名
     * @return 是否允许子字段声明
     */
    private static boolean allowsChild(JSONObject field, Object child) {
        JSONObject mapEntries = field.getJSONObject("mapEntries");
        return "object".equals(field.getString("type")) || mapEntries != null && mapEntries.containsKey(child);
    }

    /**
     * 检查多个插件的选项或数值范围是否有共同取值
     * @param definitions 各模块对同一配置项的声明
     */
    private void checkConstraints(List<Declaration> definitions) {
        // 收集各插件始终要求的选项和数值范围
        List<Object> allowed = null;
        Object minimum = null;
        Object maximum = null;
        boolean required = false;
        List<JSONObject> sources = new ArrayList<>();
        for (Declaration declaration : definitions) {
            JSONObject definition = declaration.field;
            if (definition.containsKey("validateWhen")) {
                continue;
            }
            boolean fieldRequired = definition.getBooleanValue("required");
            JSONArray rules = definition.getJSONArray("validators");
            List<JSONObject> constraints = new ArrayList<>();
            if (rules != null) {
                for (Object rule : rules) {
                    if (!((JSONObject) rule).containsKey("when")) {
                        constraints.add((JSONObject) rule);
                    }
                }
            }
            if (definition.containsKey("minimum")) {
                constraints.add(JSONObject.of("rule", "minimum", "value", definition.get("minimum")));
            }
            if (definition.containsKey("maximum")) {
                constraints.add(JSONObject.of("rule", "maximum", "value", definition.get("maximum")));
            }
            if (definition.containsKey("options")) {
                JSONArray values = new JSONArray();
                definition.getJSONArray("options").forEach(item -> values.add(((JSONObject) item).get("value")));
                constraints.add(JSONObject.of("rule", "enum", "values", values));
            }

            // 找出各插件共同允许的选项和数值范围
            List<String> limits = new ArrayList<>();
            for (JSONObject constraint : constraints) {
                String rule = constraint.getString("rule");
                fieldRequired |= "required".equals(rule);
                if ("enum".equals(rule)) {
                    JSONArray values = constraint.getJSONArray("values");
                    limits.add("仅允许 " + JSON.toJSONString(values, JSONWriter.Feature.WriteNulls));
                    if (allowed == null) {
                        allowed = new ArrayList<>(values);
                    } else {
                        allowed.removeIf(value -> values.stream().noneMatch(other -> ConfigValueUtil.isEqual(value, other)));
                    }
                }
                if ("minimum".equals(rule)) {
                    limits.add("最小值为 " + constraint.get("value"));
                    if (minimum == null || ConfigRules.compare(constraint.get("value"), ">", minimum)) {
                        minimum = constraint.get("value");
                    }
                }
                if ("maximum".equals(rule)) {
                    limits.add("最大值为 " + constraint.get("value"));
                    if (maximum == null || ConfigRules.compare(constraint.get("value"), "<", maximum)) {
                        maximum = constraint.get("value");
                    }
                }
            }
            required |= fieldRequired;
            if (fieldRequired) {
                limits.add("必填");
            }
            if (CollectionUtils.isNotEmpty(limits)) {
                JSONObject source = diagnosticSource(declaration, true);
                source.put("detail", String.join("，", limits));
                sources.add(source);
            }
        }

        // 取值范围没有交集时，根据字段是否必填记录错误或警告
        if (allowed != null && CollectionUtils.isEmpty(allowed) || minimum != null && maximum != null && ConfigRules.compare(minimum, ">", maximum)) {
            addDeclarationDiagnostic("配置项的取值要求互不兼容",
                    "没有一个值能同时满足下面列出的要求，" + (required ? "该配置项为必填，请联系对应插件作者调整取值要求" : "该配置项可以留空"),
                    sources, required);
        }
    }

    /**
     * 判断两个共享字段的类型和子结构是否兼容
     * @param a 已有字段元数据
     * @param b 新字段元数据
     * @return 是否兼容
     */
    private static boolean isCompatible(JSONObject a, JSONObject b) {
        List<?> left = a.get("type") instanceof List<?> list ? list : List.of(a.get("type"));
        List<?> right = b.get("type") instanceof List<?> list ? list : List.of(b.get("type"));
        if (!new HashSet<>(left).equals(new HashSet<>(right))) {
            return false;
        }
        if (left.contains("array") && !isCompatible(a.getJSONObject("items"), b.getJSONObject("items"))
                || left.contains("map") && !isCompatible(a.getJSONObject("values"), b.getJSONObject("values"))) {
            return false;
        }
        if (left.contains("object")) {
            JSONArray af = a.getJSONArray("fields");
            JSONArray bf = b.getJSONArray("fields");
            return af.size() == bf.size() && af.stream().allMatch(item -> bf.stream().anyMatch(other -> {
                JSONObject x = (JSONObject) item;
                JSONObject y = (JSONObject) other;
                return ConfigValueUtil.isEqual(x.get("key"), y.get("key")) && isCompatible(x, y);
            }));
        }
        return true;
    }

}
