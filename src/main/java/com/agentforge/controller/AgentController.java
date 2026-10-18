package com.agentforge.controller;

import com.agentforge.common.BusinessException;
import com.agentforge.common.Result;
import com.agentforge.dto.ChatReply;
import com.agentforge.dto.ChatRequest;
import com.agentforge.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Agent 对话接口（带多轮记忆）。
 * <p>
 * ⚠️ 这个接口不在白名单里，必须携带有效 token —— 它同时验证了认证链路与 AI 链路。
 */
@Slf4j
@Tag(name = "Agent", description = "AI 智能体对话")
@RestController
@RequestMapping("/agent")
public class AgentController {

    /**
     * 会话 id 的用户前缀分隔符。
     * <p>
     * 会话 id 的格式是 {@code u{userId}:{uuid}}，例如 {@code u1:3f2a9c1e-...}。
     * 用前缀把会话绑定到用户，是为了防止下面这个越权：
     * <p>
     * 如果不校验前缀，用户 A 只要猜到用户 B 的 conversationId，
     * 就能带着它发消息，从而【读到 B 的全部对话历史】——
     * 因为 ChatMemory 是按 conversationId 存取消息的，不认人。
     */
    private static final String USER_PREFIX_SEPARATOR = ":";

    private final ChatClient chatClient;

    public AgentController(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    /**
     * 单轮 / 多轮对话。
     * <p>
     * 第一次调用不传 conversationId，服务端生成一个并通过响应返回；
     * 前端保存后，后续调用都带上它，模型就能看到之前的上下文。
     *
     * @param request 用户消息 + 可选的会话 id
     * @return 会话 id + 模型的回答
     */
    @Operation(summary = "对话（带记忆）", description = "需要带 Authorization: Bearer <token>")
    @PostMapping("/chat")
    public Result<ChatReply> chat(@Valid @RequestBody ChatRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();

        String conversationId = resolveConversationId(loginUser, request.getConversationId());

        long startNanos = System.nanoTime();
        log.info("AI 对话请求：userId={}, conversationId={}, 消息长度={}",
                loginUser.getUserId(), conversationId, request.getMessage().length());

        try {
            // ⚠️ advisors(...) 里的 ChatMemory.CONVERSATION_ID 是必填参数。
            //    不传的话 MessageChatMemoryAdvisor 会抛 IllegalArgumentException。
            //    传了之后，advisor 会自动读历史、拼 messages、写回新消息。
            String answer = chatClient.prompt()
                    .user(request.getMessage())
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                    .call()
                    .content();

            long costMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.info("AI 对话完成：userId={}, conversationId={}, 耗时={}ms, 回答长度={}",
                    loginUser.getUserId(), conversationId, costMs,
                    answer == null ? 0 : answer.length());

            return Result.success(new ChatReply(conversationId, answer));

        } catch (Exception e) {
            // 大模型调用失败属于外部依赖故障，映射成 503 而不是 500，
            // 避免把 5xx 服务端故障监控打脏。完整堆栈必须进日志。
            long costMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.error("AI 对话失败：userId={}, conversationId={}, 耗时={}ms",
                    loginUser.getUserId(), conversationId, costMs, e);
            throw new BusinessException(503, "AI 服务暂时不可用，请稍后重试");
        }
    }

    /**
     * 决定本次对话使用哪个会话 id。
     * <p>
     * 三种情况：
     * <ol>
     *   <li>客户端没传 → 生成新会话 {@code u{userId}:{uuid}}</li>
     *   <li>客户端传了且前缀是自己的 → 沿用（这就是"多轮对话"）</li>
     *   <li>客户端传了但前缀不是自己的 → 403，防止读别人的会话</li>
     * </ol>
     * <p>
     * ⚠️ 为什么由服务端生成而不是让客户端随便传：
     * 会话 id 是 ChatMemory 的唯一定位键，谁拿到它谁就能读到那批消息。
     * 由服务端生成并强制带上用户前缀，才能保证"一个用户的会话只属于他自己"。
     *
     * @param loginUser 当前登录用户
     * @param requested 客户端传来的会话 id（可为空）
     */
    private String resolveConversationId(LoginUser loginUser, String requested) {
        String prefix = "u" + loginUser.getUserId() + USER_PREFIX_SEPARATOR;

        if (!StringUtils.hasText(requested)) {
            // 新会话。
            //
            // ⚠️ 去掉 UUID 的横线：36 字符 → 32 字符。
            //    Spring AI 官方建表脚本把 conversation_id 定义成 VARCHAR(36)，
            //    而我们还要加 "u{userId}:" 前缀 —— 带横线时 u1: + 36 = 39 字符会超长，
            //    插入时报 Data too long for column 'conversation_id'。
            //    去掉横线后 u1: + 32 = 35 字符（即使按官方 36 也装得下）。
            return prefix + UUID.randomUUID().toString().replace("-", "");
        }

        if (!requested.startsWith(prefix)) {
            // 越权访问别人的会话
            log.warn("拒绝跨用户访问会话：userId={}, 请求的 conversationId={}",
                    loginUser.getUserId(), requested);
            throw new BusinessException(403, "无权访问该会话");
        }

        return requested;
    }
}