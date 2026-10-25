package com.agentforge.controller;

import com.agentforge.common.BusinessException;
import com.agentforge.common.PageResult;
import com.agentforge.common.Result;
import com.agentforge.dto.ChatReply;
import com.agentforge.dto.ChatRequest;
import com.agentforge.dto.ConversationSummary;
import com.agentforge.dto.MessageItem;
import com.agentforge.security.LoginUser;
import com.agentforge.service.ConversationArchiveService;
import com.agentforge.service.ConversationQueryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Agent 对话接口。
 * <p>
 * 五个端点：
 * <ul>
 *   <li>{@code POST /agent/chat} —— 同步对话，等模型生成完整回答后一次性返回</li>
 *   <li>{@code POST /agent/chat/stream} —— SSE 流式对话，逐字推送</li>
 *   <li>{@code GET  /agent/conversations} —— 我的会话列表（分页）</li>
 *   <li>{@code GET  /agent/conversations/{id}/messages} —— 某会话的消息（分页）</li>
 *   <li>{@code DELETE /agent/conversation/{id}} —— 删除某个会话（记忆 + 归档）</li>
 * </ul>
 * <p>
 * ⚠️ 五个端点都不在白名单里，必须携带有效 token。
 * <p>
 * ⚠️ 类上加 {@code @Validated} 的原因：
 * 只有它能激活【方法参数】上的 {@code @Min/@Max} 校验（如分页参数）。
 * 不加的话，请求体上的 {@code @Valid} 照样生效，但 URL 参数上的约束会被静默忽略 ——
 * 这是个很容易漏的地方（"我明明写了 @Max(100) 怎么没生效"）。
 */
@Slf4j
@Validated
@Tag(name = "Agent", description = "AI 智能体对话")
@RestController
@RequestMapping("/agent")
public class AgentController {

    /**
     * SSE 连接超时时间。
     * <p>
     * ⚠️ 为什么不用 0（永不超时）：
     * {@code new SseEmitter(0L)} 表示永不超时。如果客户端异常断开
     * （断网、直接关页面）且服务端没能及时感知，这个连接会一直挂在容器里，
     * 占用一个请求线程和一个 HTTP 连接，长期运行会累积成资源泄漏。
     * <p>
     * 2 分钟足够覆盖一次完整的长回答生成，又不至于让死连接无限存活。
     */
    private static final long STREAM_TIMEOUT_MS = 120_000L;

    /** SSE 事件名：会话元信息（第一个事件，内容是 conversationId 原文） */
    private static final String EVENT_META = "meta";

    /** SSE 事件名：回答的文本分片（内容是 JSON 字符串） */
    private static final String EVENT_MESSAGE = "message";

    private static final String USER_PREFIX_SEPARATOR = ":";

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;
    private final ObjectMapper objectMapper;
    private final ConversationArchiveService archiveService;
    private final ConversationQueryService queryService;

    public AgentController(ChatClient chatClient,
                           ChatMemory chatMemory,
                           ObjectMapper objectMapper,
                           ConversationArchiveService archiveService,
                           ConversationQueryService queryService) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
        this.objectMapper = objectMapper;
        this.archiveService = archiveService;
        this.queryService = queryService;
    }

    // ==================== 同步对话 ====================

    /**
     * 同步对话（带多轮记忆）。
     */
    @Operation(summary = "对话（带记忆，同步）", description = "需要带 Authorization: Bearer <token>")
    @PostMapping("/chat")
    public Result<ChatReply> chat(@Valid @RequestBody ChatRequest request) {
        LoginUser loginUser = currentUser();
        String conversationId = resolveConversationId(loginUser, request.getConversationId());

        long startNanos = System.nanoTime();
        log.info("AI 对话请求：userId={}, conversationId={}, 消息长度={}",
                loginUser.getUserId(), conversationId, request.getMessage().length());

        try {
            // ⚠️ 用 chatResponse() 而不是 content()：
            //    content() 只取文本，把响应里的 Usage（token 用量）丢掉了。
            //    拿不到用量就无法回答"这次对话花了多少钱""哪个用户消耗最多"。
            ChatResponse response = chatClient.prompt()
                    .user(request.getMessage())
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                    // ⚠️ 把当前用户 id 传给工具（不是传给模型）：
                    //    toolContext 里的内容【不会出现在给模型的 schema 里】，
                    //    模型既看不到也伪造不了 userId。
                    //    who_am_i 这类工具靠它拿到"当前是谁在问"。
                    .toolContext(Map.of("userId", loginUser.getUserId()))
                    .call()
                    .chatResponse();

            String answer = extractText(response);
            TokenUsage usage = extractUsage(response);

            // 归档到"给人看"的表（和 ChatMemory 各自独立，见 ConversationArchiveService 注释）
            archiveQuietly(conversationId, loginUser.getUserId(),
                    request.getMessage(), answer, usage);

            long costMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.info("AI 对话完成：userId={}, conversationId={}, 耗时={}ms, 回答长度={}, token用量={}",
                    loginUser.getUserId(), conversationId, costMs,
                    answer == null ? 0 : answer.length(), usage);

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

    // ==================== 流式对话 ====================

    /**
     * 流式对话（SSE），逐字推送。
     * <p>
     * 事件格式：
     * <pre>
     * event:meta
     * data:u1:3f2a9c1e5b7d4a8f9c0e1d2b3a4f5e6d      ← 前端保存这个 conversationId
     *
     * event:message
     * data:"你"                                       ← 注意是 JSON 字符串（带引号）
     *
     * event:message
     * data:"好"
     * </pre>
     * <p>
     * ⚠️ 为什么每个分片要 JSON 序列化（带引号和转义）而不是直接发原文：
     * <p>
     * SSE 的帧格式是「一行一个 data: 字段」。如果分片里含有换行符
     * （模型输出 markdown 时极常见，比如列表和代码块），
     * 直接发会让一个 data 字段被拆成多行，前端收到的事件结构就乱了。
     * <p>
     * JSON 序列化后，换行会变成字面的 \n 两个字符，不产生真正的换行，
     * SSE 帧结构始终安全。前端解析时 JSON.parse(e.data) 即可拿回原文。
     */
    @Operation(summary = "对话（带记忆，SSE 流式）", description = "需要带 Authorization: Bearer <token>")
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@Valid @RequestBody ChatRequest request) {
        LoginUser loginUser = currentUser();
        String conversationId = resolveConversationId(loginUser, request.getConversationId());

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);

        // 保存上游 Flux 的订阅句柄，用于在客户端断开时主动取消订阅。
        // ⚠️ 用 AtomicReference 是因为这些回调可能在赋值之前就被触发。
        AtomicReference<Disposable> upstream = new AtomicReference<>();

        // ⚠️ 这三个回调是"客户端断开/超时/出错时停止继续调模型"的唯一手段。
        //    不注册的话：客户端关掉页面后，服务端仍会继续从 DeepSeek 拉数据，
        //    每次 send 都写进一个已经死掉的连接 —— 白烧 token（真金白银）。
        emitter.onCompletion(() -> disposeQuietly(upstream, conversationId, "正常完成"));
        emitter.onTimeout(() -> {
            disposeQuietly(upstream, conversationId, "超时");
            emitter.complete();
        });
        emitter.onError(t -> disposeQuietly(upstream, conversationId, "出错: " + t.getMessage()));

        // 先把 conversationId 发给前端，前端才能用它延续会话
        try {
            emitter.send(SseEmitter.event().name(EVENT_META).data(conversationId));
        } catch (IOException e) {
            log.warn("SSE 无法发送元信息，客户端可能已断开：conversationId={}", conversationId);
            emitter.completeWithError(e);
            return emitter;
        }

        long startNanos = System.nanoTime();
        long[] firstChunkNanos = {0L};

        // 累积全部已推送的分片，用于结束后写入归档表。
        // ⚠️ 为什么要自己攒：流式接口拿到的是一串文本碎片，
        //    不攒起来就没法在结束后写出"完整的回答"。
        // ⚠️ 为什么用 StringBuilder 而不是 String 拼接：
        //    StringBuilder 是 O(1) 摊还追加；String 每次 += 都新建对象，O(n²)。
        StringBuilder accumulated = new StringBuilder();

        log.info("AI 流式对话开始：userId={}, conversationId={}, 消息长度={}",
                loginUser.getUserId(), conversationId, request.getMessage().length());

        Flux<String> contentFlux = chatClient.prompt()
                .user(request.getMessage())
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                // 同同步接口：把登录用户 id 传给工具（ToolContext，不进模型上下文）
                .toolContext(Map.of("userId", loginUser.getUserId()))
                .stream()
                .content();

        Disposable subscription = contentFlux.subscribe(
                // 每个分片到达
                chunk -> {
                    if (firstChunkNanos[0] == 0L) {
                        firstChunkNanos[0] = System.nanoTime();
                        log.info("AI 流式首字节到达：conversationId={}, 首字耗时={}ms",
                                conversationId,
                                (firstChunkNanos[0] - startNanos) / 1_000_000);
                    }
                    try {
                        // 见方法注释：JSON 序列化保证分片里即使有换行也不会破坏 SSE 帧
                        String json = objectMapper.writeValueAsString(chunk);
                        emitter.send(SseEmitter.event().name(EVENT_MESSAGE).data(json));
                        // 推送成功后再累积，保证归档内容 = 用户确实收到的内容
                        accumulated.append(chunk);
                    } catch (IOException sendError) {
                        // 客户端断开：抛出去让 Reactor 取消上游订阅，停止继续消耗模型
                        throw new IllegalStateException("SSE 推送失败，客户端可能已断开", sendError);
                    }
                },
                // 出错
                error -> {
                    log.error("AI 流式对话失败：conversationId={}, 耗时={}ms",
                            conversationId,
                            (System.nanoTime() - startNanos) / 1_000_000, error);
                    // ⚠️ 出错时不写归档：
                    //    否则归档里会出现"一问半答"，用户回看时无法分辨是模型没说完
                    //    还是系统中断。宁可这次不留记录，也不要留半截脏数据。
                    emitter.completeWithError(error);
                },
                // 全部完成
                () -> {
                    long costMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long firstMs = firstChunkNanos[0] == 0L
                            ? -1L
                            : (firstChunkNanos[0] - startNanos) / 1_000_000;
                    log.info("AI 流式对话完成：conversationId={}, 总耗时={}ms, 首字耗时={}ms, 回答长度={}",
                            conversationId, costMs, firstMs, accumulated.length());

                    // ⚠️ token 用量传 null：流式接口用的是 .content()，
                    //    只拿得到文本，拿不到 Usage。要拿用量得改用 .chatResponse()
                    //    并逐块解析，属于后续优化项。
                    archiveQuietly(conversationId, loginUser.getUserId(),
                            request.getMessage(), accumulated.toString(), null);

                    emitter.complete();
                }
        );

        upstream.set(subscription);
        return emitter;
    }

    // ==================== 会话查询 ====================

    /**
     * 我的会话列表（按最后活跃时间倒序）。
     * <p>
     * ⚠️ 用 user_id 过滤，而不是从 conversationId 前缀推：
     * 前者能直接命中 {@code idx_user_update(user_id, update_time)} 索引，
     * 后者要靠 {@code LIKE 'u1:%'}，语义也更脆弱。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数，最大 100（Service 层还会再兜一次）
     */
    @Operation(summary = "我的会话列表", description = "需要带 Authorization: Bearer <token>")
    @GetMapping("/conversations")
    public Result<PageResult<ConversationSummary>> listConversations(
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = ConversationQueryService.MAX_PAGE_SIZE, message = "每页最多 100 条") int size) {

        LoginUser loginUser = currentUser();
        PageResult<ConversationSummary> result = queryService.listByUser(loginUser.getUserId(), page, size);

        log.debug("查询会话列表：userId={}, page={}, size={}, total={}",
                loginUser.getUserId(), page, size, result.getTotal());

        return Result.success(result);
    }

    /**
     * 某个会话下的消息列表（按时间正序）。
     * <p>
     * ⚠️ 必须先做归属校验（复用 {@link #resolveConversationId}）：
     * 否则用户 A 拿到 B 的 conversationId 就能读 B 的完整对话 ——
     * 这比"通过模型间接泄露"更直接、更严重。
     *
     * @param conversationId 会话 id（形如 u1:xxxx）
     */
    @Operation(summary = "会话消息列表", description = "需要带 Authorization: Bearer <token>")
    @GetMapping("/conversations/{conversationId}/messages")
    public Result<PageResult<MessageItem>> listMessages(
            @PathVariable String conversationId,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = ConversationQueryService.MAX_PAGE_SIZE, message = "每页最多 100 条") int size) {

        LoginUser loginUser = currentUser();

        // 归属校验：前缀不是自己的直接 403
        String resolved = resolveConversationId(loginUser, conversationId);

        PageResult<MessageItem> result = queryService.listMessages(resolved, page, size);

        log.debug("查询会话消息：userId={}, conversationId={}, total={}",
                loginUser.getUserId(), resolved, result.getTotal());

        return Result.success(result);
    }

    // ==================== 会话清理 ====================

    /**
     * 清空指定会话的记忆。
     * <p>
     * ⚠️ 为什么需要这个接口：
     * 记忆表 SPRING_AI_CHAT_MEMORY 只增不减。没有删除能力的话，
     * 长期运行会无限膨胀；用户也没有"重新开始一段对话"的入口
     * （虽然不传 conversationId 就能开新会话，但旧会话的数据仍然留在库里）。
     * <p>
     * ⚠️ 同样要校验归属：否则用户 A 可以删掉用户 B 的会话。
     */
    @Operation(summary = "清空会话记忆", description = "需要带 Authorization: Bearer <token>")
    @DeleteMapping("/conversation/{conversationId}")
    public Result<Void> clearConversation(@PathVariable String conversationId) {
        LoginUser loginUser = currentUser();
        // 复用同一套归属校验：前缀不是自己的直接 403
        String resolved = resolveConversationId(loginUser, conversationId);

        chatMemory.clear(resolved);

        // ⚠️ 归档表也要删，而且删除失败必须让整个请求失败（和"归档"相反）：
        //    归档是附加能力，失败可吞；删除是用户的明确意图，
        //    如果只清了模型的窗口、归档还留着，用户下次查历史会发现"删了又回来了"。
        //    这里不加 try-catch —— 让异常抛出，事务回滚，返回 500 让用户重试。
        archiveService.deleteConversation(resolved);

        log.info("已删除会话（记忆 + 归档）：userId={}, conversationId={}",
                loginUser.getUserId(), resolved);

        return Result.<Void>success(null);
    }

    // ==================== 私有方法 ====================

    /**
     * 取当前登录用户。
     */
    private LoginUser currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return (LoginUser) authentication.getPrincipal();
    }

    /**
     * 从响应里取纯文本回答。
     */
    private String extractText(ChatResponse response) {
        if (response == null || response.getResult() == null) {
            return null;
        }
        return response.getResult().getOutput().getText();
    }

    /**
     * token 用量快照。
     * <p>
     * ⚠️ 为什么用 record 而不是三个散装 Integer：
     * 三个参数在一起传递时，顺序错了编译器不会报错（都是 Integer），
     * 而 record 有字段名，{@code usage.promptTokens()} 一目了然。
     * <p>
     * 三个字段都可能是 {@code null} —— 不是所有模型/响应都带完整用量。
     */
    private record TokenUsage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        @Override
        public String toString() {
            return "prompt=" + promptTokens
                    + ", completion=" + completionTokens
                    + ", total=" + totalTokens;
        }
    }

    /**
     * 从响应里提取 token 用量。
     * <p>
     * ⚠️ 全程做空值防御：不同模型/供应商返回的 Usage 字段完整性不一样，
     * 有的只有 prompt/completion，有的连 usage 整个都没有。
     * 统计字段缺失绝不该影响主流程 —— 拿不到就返回 null，让调用方处理。
     *
     * @return 用量快照；响应或用量缺失时返回 {@code null}
     */
    private TokenUsage extractUsage(ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return null;
        }
        Usage usage = response.getMetadata().getUsage();
        if (usage == null) {
            return null;
        }
        try {
            return new TokenUsage(
                    usage.getPromptTokens(),
                    usage.getCompletionTokens(),
                    usage.getTotalTokens());
        } catch (Exception e) {
            // 某些实现的 getTotalTokens() 会在 prompt/completion 为空时抛异常
            log.debug("token 用量解析失败，本次不记录：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 归档一轮对话，失败只记日志、不影响主流程。
     * <p>
     * ⚠️ 为什么必须吞掉异常：
     * 归档是"附加能力"（让用户能回看历史），模型回答才是"主功能"。
     * 如果归档失败让整个请求抛 503，就是让次要失败压垮主要功能 ——
     * 用户明明拿到了回答，却因为"历史没存上"而报错。
     * <p>
     * ⚠️ 但也绝不能静默吞：必须 log.error 留下堆栈，
     * 否则归档长期失败你完全不知道（用户会先发现"我的历史少了"）。
     */
    private void archiveQuietly(String conversationId, Long userId, String userMessage,
                                String assistantMessage, TokenUsage usage) {
        try {
            archiveService.archiveTurn(
                    conversationId,
                    userId,
                    ConversationArchiveService.buildTitle(userMessage),
                    userMessage,
                    assistantMessage,
                    usage == null ? null : usage.promptTokens(),
                    usage == null ? null : usage.completionTokens(),
                    usage == null ? null : usage.totalTokens());
        } catch (Exception e) {
            log.error("对话归档失败（不影响本次回答）：conversationId={}, userId={}",
                    conversationId, userId, e);
        }
    }

    /**
     * 停止上游订阅。
     * <p>
     * dispose() 是幂等的，重复调用安全。这里包一层只为了统一打日志。
     */
    private void disposeQuietly(AtomicReference<Disposable> upstream,
                                String conversationId,
                                String reason) {
        Disposable d = upstream.get();
        if (d != null && !d.isDisposed()) {
            d.dispose();
            log.info("已停止上游模型订阅：conversationId={}, 原因={}", conversationId, reason);
        }
    }

    /**
     * 决定本次对话使用哪个会话 id，并校验归属。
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
            log.warn("拒绝跨用户访问会话：userId={}, 请求的 conversationId={}",
                    loginUser.getUserId(), requested);
            throw new BusinessException(403, "无权访问该会话");
        }

        return requested;
    }
}
