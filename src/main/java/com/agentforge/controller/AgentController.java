package com.agentforge.controller;

import com.agentforge.common.BusinessException;
import com.agentforge.common.Result;
import com.agentforge.dto.ChatRequest;
import com.agentforge.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 对话接口。
 * <p>
 * 这是第 2 步的第一个接口，用来验证 Spring AI 到 DeepSeek 的整条链路是通的。
 * 目前只有单轮问答 —— 不带历史、不带工具。后续会逐步加上：
 * 第 3 步：工具注册与编排；第 4 步：多轮记忆与上下文裁剪。
 * <p>
 * ⚠️ <b>这个接口不在白名单里</b>，所以必须携带有效 token 才能访问。
 * 也就是说它同时验证了两件事：认证链路 + AI 链路。
 */
@Slf4j
@Tag(name = "Agent", description = "AI 智能体对话")
@RestController
@RequestMapping("/agent")
public class AgentController {

    private final ChatClient chatClient;

    public AgentController(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    /**
     * 单轮对话。
     * <p>
     * 每次请求都是独立的（无历史上下文），等价于"向模型提一个问，拿一个答"。
     *
     * @param request 用户消息
     * @return 模型的回答文本
     */
    @Operation(summary = "单轮对话", description = "需要带 Authorization: Bearer <token>")
    @PostMapping("/chat")
    public Result<String> chat(@Valid @RequestBody ChatRequest request) {
        // 当前登录用户 —— 目前只用于日志，第 4 步做会话归属时会真正用到。
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();

        long startNanos = System.nanoTime();
        log.info("AI 对话请求：userId={}, 消息长度={}", loginUser.getUserId(), request.getMessage().length());

        try {
            // 调用链路：ChatClient → DeepSeekChatModel → HTTP → api.deepseek.com
            //
            // prompt()      开始构造一次请求
            // user(...)     本次的用户消息（system 提示词在 AiConfig 里已设为默认值）
            // call()        同步阻塞调用（流式用 stream()）
            // content()     取出纯文本回答
            String answer = chatClient.prompt()
                    .user(request.getMessage())
                    .call()
                    .content();

            long costMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.info("AI 对话完成：userId={}, 耗时={}ms, 回答长度={}",
                    loginUser.getUserId(), costMs, answer == null ? 0 : answer.length());

            return Result.success(answer);

        } catch (Exception e) {
            // ⚠️ 为什么在这里把异常转成 BusinessException(503)：
            //
            // 大模型调用失败（网络抖动、限流、余额不足、key 失效）属于【外部依赖故障】，
            // 不是本系统的 bug，也不是客户端的错。
            // 如果直接抛出去，会掉进 GlobalExceptionHandler 的兜底分支返回 500，
            // 语义上变成了"我们的服务坏了"，会把 5xx 监控打脏。
            //
            // 用 503 Service Unavailable 表达"依赖的外部服务暂时不可用"最贴切。
            //
            // ⚠️ 但完整堆栈必须进日志 —— 否则线上无法区分是 key 失效还是限流。
            long costMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.error("AI 对话失败：userId={}, 耗时={}ms", loginUser.getUserId(), costMs, e);
            throw new BusinessException(503, "AI 服务暂时不可用，请稍后重试");
        }
    }
}
