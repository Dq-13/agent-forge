package com.agentforge.service;

import com.agentforge.entity.ChatMessage;
import com.agentforge.mapper.ChatMessageMapper;
import com.agentforge.mapper.ConversationMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话归档服务 —— 把每一轮对话写进"给人看"的表。
 * <p>
 * ⚠️ 它和 Spring AI 的 ChatMemory 是两套东西，同时存在、各管一头：
 * <ul>
 *   <li><b>ChatMemory</b>（由 {@code MessageChatMemoryAdvisor} 自动写）：
 *       存进 {@code spring_ai_chat_memory}，只留最近 20 条，
 *       超出窗口的老消息会被<b>物理删除</b>。它服务的是"给模型喂上下文"。</li>
 *   <li><b>本服务</b>：存进 {@code conversation} + {@code message}，
 *       <b>全量保留</b>。它服务的是"用户回看历史"。</li>
 * </ul>
 * 如果只保留 ChatMemory，用户就永远看不到 10 轮之前的对话 ——
 * 因为那些数据已经被窗口淘汰掉了，不是"没显示"，是"真的没了"。
 */
@Service
public class ConversationArchiveService {

    private final ConversationMapper conversationMapper;
    private final ChatMessageMapper messageMapper;

    /**
     * 构造器注入。
     * <p>
     * ⚠️ 字段声明成 {@code final} 就必须有构造器赋值，否则编译不过 ——
     * 这是"编译期保证依赖不为 null"的好处，也是为什么推荐构造器注入而不是字段注入。
     */
    public ConversationArchiveService(ConversationMapper conversationMapper,
                                      ChatMessageMapper messageMapper) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
    }

    /**
     * 归档一轮对话（一条 user + 一条 assistant）。
     * <p>
     * ⚠️ 为什么加 {@code @Transactional}：
     * 这里要写 1 次会话 + 2 次消息，共 3 个写操作。
     * 如果中途失败（比如 assistant 消息的 content 超长被拒），
     * 不加事务就会留下"有 user 消息但没有 assistant 回答"的半截数据，
     * 下次查历史时看到一问没有一答，很困惑。
     * <p>
     * ⚠️ {@code rollbackFor = Exception.class} 不能省：
     * Spring 默认只对 RuntimeException 和 Error 回滚，
     * 对受检异常（checked exception）不回滚。
     *
     * @param conversationId 会话 id（含 u{userId}: 前缀，归属已由 Controller 校验过）
     * @param userId         所属用户，取自 JWT
     * @param title          会话标题（取首条用户消息，只在会话首次创建时写入）
     * @param userMessage    用户这一轮说的话
     * @param assistantMessage 模型的回答
     * @param promptTokens     输入 token（可能为 null —— 不是所有响应都带用量）
     * @param completionTokens 输出 token（可能为 null）
     * @param totalTokens      总 token（可能为 null）
     */
    @Transactional(rollbackFor = Exception.class)
    public void archiveTurn(String conversationId, Long userId, String title,
                            String userMessage, String assistantMessage,
                            Integer promptTokens, Integer completionTokens, Integer totalTokens) {

        // ① 会话不存在就建，存在就只更新 update_time
        //    用 INSERT ... ON DUPLICATE KEY UPDATE 一条 SQL 搞定，避免先查后插的竞态
        conversationMapper.upsert(conversationId, userId, title);

        // ② 用户消息（token 三个字段留空 —— 用量属于"这一次模型回答"，不属于提问）
        ChatMessage u = new ChatMessage();
        u.setConversationId(conversationId);
        u.setRole("user");
        u.setContent(userMessage);
        messageMapper.insert(u);

        // ③ 模型回答（带上这一轮的 token 用量）
        ChatMessage a = new ChatMessage();
        a.setConversationId(conversationId);
        a.setRole("assistant");
        a.setContent(assistantMessage);
        a.setPromptTokens(promptTokens);
        a.setCompletionTokens(completionTokens);
        a.setTotalTokens(totalTokens);
        messageMapper.insert(a);
    }

    /**
     * 删除某个会话的全部归档数据（消息 + 会话本身）。
     * <p>
     * ⚠️ 为什么要和 ChatMemory 的 clear 一起调用：
     * 用户点"删除会话"时，他期望的是"这条会话消失"。
     * 如果只清 ChatMemory（模型的窗口）而留着归档表，
     * 用户下次查历史还能看到它 —— 与"删除"的语义不符。
     * <p>
     * ⚠️ 这里用物理删除而不是逻辑删除：
     * 归档表加了 deleted 列的话，所有查询都要带 {@code deleted = 0}，
     * 漏一处就会把已删除的会话查出来。在"用户主动删除"这种明确场景下，
     * 物理删除更简单也更不容易出错。
     * （真正的合规要求"不可删除"时才考虑逻辑删除 + 定期归档。）
     *
     * @param conversationId 会话 id（归属已由 Controller 校验过）
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteConversation(String conversationId) {
        // 先删子表（消息），再删主表（会话）—— 这个顺序在有外键时是必须的；
        // 这里虽然没有建外键，但保持这个习惯，将来加外键时不用改代码。
        messageMapper.delete(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getConversationId, conversationId));
        conversationMapper.deleteById(conversationId);
    }

    /**
     * 从首条用户消息生成会话标题。
     * <p>
     * 规则：去掉首尾空白、把连续空白压成一个空格、截断到 100 字符
     * （和 {@code conversation.title VARCHAR(100)} 的列宽对齐 ——
     * 校验/截断规则必须和存储容量一致，否则会 Data too long）。
     * <p>
     * ⚠️ 这里用"截断"而不是"报错"：标题只是辅助信息，
     * 用户发了一句 500 字的话，不该因为标题太长就整个对话失败。
     */
    public static String buildTitle(String firstUserMessage) {
        if (firstUserMessage == null || firstUserMessage.isBlank()) {
            return null;
        }
        String normalized = firstUserMessage.strip().replaceAll("\\s+", " ");
        return normalized.length() <= 100 ? normalized : normalized.substring(0, 100);
    }
}
