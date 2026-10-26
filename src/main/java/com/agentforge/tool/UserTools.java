package com.agentforge.tool;

import com.agentforge.entity.User;
import com.agentforge.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

/**
 * 用户相关的工具。
 * <p>
 * ⚠️ 为什么工具要单独成类，而不是塞进 UserService：
 * Service 是"内部业务逻辑"，工具是"暴露给模型的能力"。
 * 两者受众不同：Service 只被自己的代码调用，工具会被模型按描述选择调用。
 * 混在一起会导致 Service 的方法名/注释被"为模型写"的需求污染。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserTools implements AgentTool {

    private final UserMapper userMapper;

    /**
     * 统计用户总数。
     * <p>
     * ⚠️ description 是【写给它模型看的提示词】，不是给人看的注释。
     * 模型靠它判断"什么时候该调用我"，所以要把触发场景写进去。
     */
    @Tool(name = "count_users",
            description = "统计系统当前的注册用户总数。当用户询问“有多少用户”“用户数量”“注册了多少人”时调用。")
    public String countUsers() {
        Long total = userMapper.selectCount(null);
        log.info("工具调用：count_users → {}", total);
        return "系统当前共有 " + total + " 个用户";
    }

    /**
     * 查当前登录用户自己的信息。
     * <p>
     * ⚠️ 注意参数 {@link ToolContext}：
     * 它不是"模型传的参数"，而是【服务端通过 toolContext(...) 填进来的】。
     * 因此它不会出现在给模型的 schema 里 —— 模型既看不到 userId，也无法伪造。
     * <p>
     * ⚠️ 为什么不用 SecurityContextHolder：
     * 流式场景下工具可能在 Reactor 线程执行，SecurityContext 是 ThreadLocal，
     * 那条线程上没有登录信息。ToolContext 随请求对象传递，与线程无关。
     */
    @Tool(name = "who_am_i",
            description = "查询当前登录用户自己的用户名和角色。当用户询问“我是谁”“我的账号”“我是什么角色”时调用。")
    public String whoAmI(ToolContext context) {
        Object value = context.getContext().get("userId");
        if (!(value instanceof Long userId)) {
            // 抛出而不是静默返回：这说明服务端没把 userId 传进来，是代码 bug，不是用户问题
            throw new IllegalStateException("缺少当前用户上下文（userId），无法查询个人信息");
        }

        // ⚠️ 只查 username / role 两列，不用 selectById：
        //    这里不需要（也不应该）把 password 哈希读进内存 ——
        //    工具是暴露给模型的路径，调用方完全不可信。
        User user = userMapper.selectProfileById(userId);
        if (user == null) {
            return "未找到当前登录用户的记录";
        }

        log.info("工具调用：who_am_i, userId={}", userId);
        return "当前用户：" + user.getUsername() + "，角色：" + user.getRole();
    }
}