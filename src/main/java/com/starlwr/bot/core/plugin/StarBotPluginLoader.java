package com.starlwr.bot.core.plugin;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.ResourceLoaderAware;
import org.springframework.context.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.type.MethodMetadata;
import org.springframework.core.type.StandardMethodMetadata;
import org.springframework.stereotype.Component;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/**
 * StarBot 插件加载器
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class StarBotPluginLoader implements EnvironmentAware, ResourceLoaderAware, BeanFactoryAware, BeanDefinitionRegistryPostProcessor {
    /**
     * 应用环境
     */
    private Environment environment;

    /**
     * 资源加载器
     */
    private ResourceLoader resourceLoader;

    /**
     * Spring 条件判定器
     */
    private Object evaluator;

    /**
     * Spring 条件判定方法
     */
    private Method shouldSkipMethod;

    /**
     * Bean 工厂
     */
    private BeanFactory beanFactory;

    /**
     * StarBot 插件加载准备
     */
    private StarBotPluginPreparation preparation;

    /**
     * 已加载插件列表
     */
    private final List<StarBotPlugin> plugins = new ArrayList<>();

    @Override
    public void setEnvironment(@NonNull Environment environment) {
        this.environment = environment;
    }

    @Override
    public void setResourceLoader(@NonNull ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    @Override
    public void setBeanFactory(@NonNull BeanFactory beanFactory) {
        this.beanFactory = beanFactory;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(@NonNull BeanDefinitionRegistry registry) {
        // 读取可加载的插件列表
        preparation = beanFactory.getBeanProvider(StarBotPluginPreparation.class).getIfAvailable();
        if (preparation == null || preparation.getClassLoader() == null) {
            throw new IllegalStateException("StarBot 插件尚未准备完成");
        }

        List<StarBotPlugin> candidates = preparation.getPreparedPlugins();
        if (CollectionUtils.isEmpty(candidates)) {
            log.info("没有需要加载的 StarBot 插件");
            return;
        }

        log.info("开始加载 StarBot 插件");

        // 逐个注册插件组件，记录成功注册组件的插件
        for (StarBotPlugin plugin : candidates) {
            if (registerPluginComponents(registry, plugin)) {
                plugins.add(plugin);
            }
        }

        // 由 Spring 解析后注册的插件类
        if (CollectionUtils.isEmpty(plugins)) {
            log.info("没有需要加载的 StarBot 插件");
        } else {
            beanFactory.getBean(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME, ConfigurationClassPostProcessor.class).processConfigBeanDefinitions(registry);
            log.info("成功加载了 {} 个 StarBot 插件", plugins.size());
        }
    }

    /**
     * 获取已加载的插件列表
     * @return 已加载的插件列表
     */
    public List<StarBotPlugin> getPlugins() {
        return List.copyOf(plugins);
    }

    /**
     * 注册单个插件的组件
     * @param registry Bean 定义注册表
     * @param plugin 插件
     * @return 是否至少注册了一个组件
     */
    private boolean registerPluginComponents(BeanDefinitionRegistry registry, StarBotPlugin plugin) {
        // 读取插件类，发现组件后立即尝试注册
        List<Class<?>> registered = new ArrayList<>();
        boolean hasCandidate = false;
        boolean classLoadFailed = false;
        String fileName = plugin.getJarFile().getName();
        for (String className : plugin.getComponentClassNames()) {
            Class<?> clazz;
            try {
                clazz = Class.forName(className, false, preparation.getClassLoader());
                if (clazz.isInterface() || Modifier.isAbstract(clazz.getModifiers()) || !clazz.isAnnotationPresent(StarBotComponent.class)) {
                    continue;
                }
            } catch (Exception | LinkageError e) {
                classLoadFailed = true;
                log.error("加载 StarBot 组件 {} - {} 异常", fileName, className, e);
                continue;
            }

            hasCandidate = true;
            log.debug("加载 StarBot 组件：{} - {}", fileName, clazz.getName());
            if (registerComponent(registry, fileName, clazz)) {
                registered.add(clazz);
            }
        }

        // 保存成功注册的组件并输出插件加载结果
        plugin.setComponentClasses(registered);
        if (CollectionUtils.isEmpty(registered)) {
            String reason = classLoadFailed ? "组件加载失败" : hasCandidate ? "无满足注册条件的组件" : "无可注册的组件";
            preparation.recordRegistrationFailure(plugin, reason);
            log.error("已跳过加载插件 {}：{}", fileName, reason);
            return false;
        }

        StarBotPluginMeta meta = plugin.getMeta();
        log.info("已加载插件 {} v{} --{}：{}", meta.getName(), meta.getVersion(), meta.getAuthor(), meta.getDescription());
        return true;
    }

    /**
     * 检查注册条件并注册组件的 Bean 定义
     * @param registry Bean 定义注册表
     * @param fileName 插件文件名
     * @param clazz 组件类
     * @return 是否成功注册组件
     */
    private boolean registerComponent(BeanDefinitionRegistry registry, String fileName, Class<?> clazz) {
        // 生成 Bean 定义并判断注册条件
        AnnotatedGenericBeanDefinition beanDefinition = new AnnotatedGenericBeanDefinition(clazz);
        String beanName = new AnnotationBeanNameGenerator().generateBeanName(beanDefinition, registry);
        AnnotationConfigUtils.processCommonDefinitionAnnotations(beanDefinition);
        if (shouldSkip(registry, beanDefinition)) {
            log.debug("StarBot 组件：{} - {} 不满足 @Conditional 条件，不注册至 Spring 容器中", fileName, clazz.getName());
            return false;
        }

        // 移除被替换的 Bean 定义，设置作用域并注册组件
        AnnotatedTypeMetadata metadata = beanDefinition.getMetadata();
        removeBeanDefinitions(registry, fileName, clazz, metadata.getAnnotationAttributes(RemoveBeanDefinition.class.getName()));
        Map<String, Object> scope = metadata.getAnnotationAttributes(Scope.class.getName());
        if (scope != null && BeanDefinition.SCOPE_PROTOTYPE.equals(scope.get("value"))) {
            beanDefinition.setScope(BeanDefinition.SCOPE_PROTOTYPE);
        }
        registry.registerBeanDefinition(beanName, beanDefinition);
        return true;
    }

    /**
     * 检查组件是否满足 @Conditional 条件
     * @param registry Bean 定义注册表
     * @param beanDefinition Bean 定义
     * @return 组件是否满足 @Conditional 条件
     */
    private boolean shouldSkip(BeanDefinitionRegistry registry, AnnotatedBeanDefinition beanDefinition) {
        if (evaluator == null || shouldSkipMethod == null) {
            try {
                Class<?> clazz = Class.forName("org.springframework.context.annotation.ConditionEvaluator", false, getClass().getClassLoader());

                Constructor<?> constructor = clazz.getDeclaredConstructor(BeanDefinitionRegistry.class, Environment.class, ResourceLoader.class);
                constructor.setAccessible(true);

                evaluator = constructor.newInstance(
                        registry,
                        environment,
                        resourceLoader
                );

                shouldSkipMethod = clazz.getDeclaredMethod("shouldSkip", AnnotatedTypeMetadata.class, ConfigurationCondition.ConfigurationPhase.class);
                shouldSkipMethod.setAccessible(true);
            } catch (Exception e) {
                throw new RuntimeException("调用 ConditionEvaluator.shouldSkip 失败", e);
            }
        }

        try {
            return (boolean) shouldSkipMethod.invoke(evaluator, beanDefinition.getMetadata(), ConfigurationCondition.ConfigurationPhase.PARSE_CONFIGURATION) || (boolean) shouldSkipMethod.invoke(evaluator, beanDefinition.getMetadata(), ConfigurationCondition.ConfigurationPhase.REGISTER_BEAN);
        } catch (Exception e) {
            throw new RuntimeException("调用 ConditionEvaluator.shouldSkip 失败", e);
        }
    }

    /**
     * 移除插件组件声明的 Bean 定义
     * @param registry Bean 定义注册表
     * @param fileName 插件文件名
     * @param componentClass 插件组件类
     * @param attributes 移除注解属性映射
     */
    private void removeBeanDefinitions(BeanDefinitionRegistry registry, String fileName, Class<?> componentClass, Map<String, Object> attributes) {
        if (attributes == null) {
            return;
        }

        // 收集匹配的 Bean 定义，优先记录按名称匹配的结果
        Map<String, Class<?>> removals = new LinkedHashMap<>();
        for (String name : (String[]) attributes.get("name")) {
            removals.put(name, null);
        }
        Class<?>[] types = (Class<?>[]) attributes.get("type");
        if (types.length > 0) {
            for (String name : registry.getBeanDefinitionNames()) {
                if (removals.containsKey(name)) {
                    continue;
                }

                Class<?> beanType = getClassByBeanDefinition(registry.getBeanDefinition(name));
                if (beanType != null) {
                    Arrays.stream(types)
                            .filter(type -> type.isAssignableFrom(beanType))
                            .findFirst()
                            .ifPresent(type -> removals.put(name, type));
                }
            }
        }

        // 移除 Bean 定义并打印日志
        removals.forEach((name, type) -> {
            if (registry.containsBeanDefinition(name)) {
                registry.removeBeanDefinition(name);
                if (type == null) {
                    log.debug("StarBot 组件：{} - {} 根据名称移除类定义：{}", fileName, componentClass.getName(), name);
                } else {
                    log.debug("StarBot 组件：{} - {} 根据类型 {} 移除类定义：{}", fileName, componentClass.getName(), type.getName(), name);
                }
            }
        });
    }

    /**
     * 根据 BeanDefinition 获取 Class
     * @param beanDefinition 类定义
     * @return Class 实例
     */
    private Class<?> getClassByBeanDefinition(BeanDefinition beanDefinition) {
        Class<?> clazz = beanDefinition.getResolvableType().resolve();
        if (clazz != null) {
            return clazz;
        }

        if (beanDefinition.getBeanClassName() != null) {
            try {
                clazz = Class.forName(beanDefinition.getBeanClassName(), false, preparation.getClassLoader());
            } catch (Exception ignored) {
            }

            if (clazz != null) {
                return clazz;
            }
        }

        Object source = beanDefinition.getSource();
        if (source instanceof StandardMethodMetadata metadata) {
            return metadata.getIntrospectedMethod().getReturnType();
        } else if (source instanceof MethodMetadata metadata) {
            try {
                return Class.forName(metadata.getReturnTypeName(), false, preparation.getClassLoader());
            } catch (Exception ignored) {
            }
        }

        return null;
    }
}
