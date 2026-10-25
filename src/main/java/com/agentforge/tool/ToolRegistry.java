package com.agentforge.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工具注册中心 —— 把散落的 {@code @Tool} 方法汇总成框架认识的 {@link ToolCallback}。
 * <p>
 * ⚠️ 它做两件事：
 * <ol>
 *   <li><b>收集</b>：靠构造器注入 {@code List<AgentTool>}，自动拿到所有工具类。
 *       加新工具不需要改这个类。</li>
 *   <li><b>按名索引</b>：{@link #names()} / {@link #byName(String)} 支持后续
 *       “只给模型注册一部分工具”的筛选（全注册会让每次请求多付几千 token，
 *       也会提高模型选错的概率）。</li>
 * </ol>
 * <p>
 * ⚠️ 为什么在构造器里一次性构建，而不是每次调用时反射扫描：
 * schema 生成靠反射，有开销。注册表是【启动时固化】的，
 * 工具集合在运行期不会变（Spring Bean 不会动态增减）。
 */
@Slf4j
@Component
public class ToolRegistry {

    private final ToolCallback[] callbacks;
    private final Map<String, ToolCallback> byName;

    public ToolRegistry(List<AgentTool> toolObjects) {
        if (toolObjects == null || toolObjects.isEmpty()) {
            log.warn("没有发现任何 AgentTool 实现，模型将无法调用工具");
            this.callbacks = new ToolCallback[0];
            this.byName = Map.of();
            return;
        }

        // 反射解析所有 @Tool 方法 → 生成 ToolCallback（含 JSON Schema）
        this.callbacks = MethodToolCallbackProvider.builder()
                .toolObjects(toolObjects.toArray())
                .build()
                .getToolCallbacks();

        // 按名索引；用 LinkedHashMap 保留声明顺序，便于日志排查
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (ToolCallback cb : callbacks) {
            String name = cb.getToolDefinition().name();
            if (map.put(name, cb) != null) {
                // ⚠️ 重名工具会让模型只认识其中一个，且调用结果不可预测，必须让启动就失败
                throw new IllegalStateException("工具名重复：" + name);
            }
        }
        this.byName = Collections.unmodifiableMap(map);

        log.info("工具注册完成，共 {} 个：{}", callbacks.length, map.keySet());
    }

    /** 全部工具的 ToolCallback（给 ChatClient 用） */
    public ToolCallback[] all() {
        return callbacks.clone();
    }

    /** 全部工具名 */
    public Set<String> names() {
        return byName.keySet();
    }

    /** 按名取单个工具；不存在返回 null */
    public ToolCallback byName(String name) {
        return byName.get(name);
    }

    /** 按名取子集（阶段 2 做“按场景筛选”时用） */
    public ToolCallback[] select(String... names) {
        return Arrays.stream(names)
                .map(byName::get)
                .filter(java.util.Objects::nonNull)
                .toArray(ToolCallback[]::new);
    }
}