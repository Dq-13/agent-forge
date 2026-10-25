package com.agentforge.tool;

/**
 * 工具类的标记接口。
 * <p>
 * ⚠️ 它没有任何方法 —— 只是个"标记"，作用是让 Spring 能一次性注入
 * 所有实现了它的 Bean（{@code List<AgentTool>}）。
 * <p>
 * ⚠️ 为什么需要它：{@code @Tool} 注解标在【方法】上，不在类上，
 * 所以无法用 "扫描带某注解的 Bean" 来发现工具类。
 * 用标记接口是绕开这个限制最简单的方式。
 * <p>
 * ⚠️ 加新工具的完整动作：新建一个类 → 加 {@code @Component} → 实现本接口
 * → 在方法上加 {@code @Tool}。不需要改动任何已有代码。
 */
public interface AgentTool {
}