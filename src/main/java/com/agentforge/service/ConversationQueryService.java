package com.agentforge.service;

import com.agentforge.common.PageResult;
import com.agentforge.dto.ConversationSummary;
import com.agentforge.dto.MessageItem;
import com.agentforge.entity.ChatMessage;
import com.agentforge.entity.Conversation;
import com.agentforge.mapper.ChatMessageMapper;
import com.agentforge.mapper.ConversationMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 会话与消息的查询服务（只读）。
 * <p>
 * ⚠️ 为什么和 {@link ConversationArchiveService} 分成两个类：
 * 一个是写（归档/删除），一个是读（列表/翻页）。分开的好处：
 * <ul>
 *   <li>职责单一：读的方法不会不小心改动数据</li>
 *   <li>将来读压力大时，可以只给读服务加缓存、加读写分离数据源</li>
 *   <li>测试更容易：读服务只依赖查询，不需要构造写入场景</li>
 * </ul>
 * 这不需要搞成完整的 CQRS，但"读写分开两个类"是很低成本的收益。
 */
@Service
public class ConversationQueryService {

    /**
     * 单页最大条数。
     * <p>
     * ⚠️ 为什么必须限制上限：分页参数由客户端控制，
     * 不限制的话 {@code size=100000} 就是一个免费的拖库接口 ——
     * 一次请求把整张表拉走，还能打满数据库连接和网络。
     * 100 是"够用且不至于被滥用"的值。
     */
    public static final int MAX_PAGE_SIZE = 100;

    private final ConversationMapper conversationMapper;
    private final ChatMessageMapper messageMapper;

    public ConversationQueryService(ConversationMapper conversationMapper,
                                    ChatMessageMapper messageMapper) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
    }

    /**
     * 查某个用户的会话列表，按"最后活跃时间"倒序。
     * <p>
     * ⚠️ 这里用 {@code user_id} 过滤，而不是用 id 前缀 {@code LIKE 'u1:%'}：
     * <ul>
     *   <li>LIKE 前缀匹配虽然能走索引，但语义不清晰（靠字符串格式表达业务含义）</li>
     *   <li>一旦前缀格式变化（比如支持团队共享会话），LIKE 方案立刻失效</li>
     *   <li>而 {@code user_id} 是显式字段，{@code idx_user_update(user_id, update_time)}
     *       正好覆盖"按用户过滤 + 按时间排序"这个查询</li>
     * </ul>
     *
     * @param userId 当前登录用户（来自 JWT，不是客户端传的）
     */
    public PageResult<ConversationSummary> listByUser(Long userId, int page, int size) {
        int safeSize = normalizeSize(size);

        Page<Conversation> paging = new Page<>(page, safeSize);
        LambdaQueryWrapper<Conversation> wrapper = new LambdaQueryWrapper<Conversation>()
                .eq(Conversation::getUserId, userId)
                .orderByDesc(Conversation::getUpdateTime);

        Page<Conversation> result = conversationMapper.selectPage(paging, wrapper);

        List<ConversationSummary> items = result.getRecords().stream()
                .map(c -> new ConversationSummary(
                        c.getId(),
                        c.getTitle(),
                        c.getCreateTime(),
                        c.getUpdateTime()))
                .toList();

        return new PageResult<>(items, result.getTotal(), result.getCurrent(),
                result.getSize(), result.getPages());
    }

    /**
     * 查某个会话下的消息，按时间正序（最早的在前，符合阅读顺序）。
     * <p>
     * ⚠️ 排序为什么要加 {@code id} 兜底：
     * {@code create_time} 是 {@code DATETIME}，精度只到【秒】。
     * 一次对话会连续写入 user + assistant 两条消息，它们很可能落在同一秒里 ——
     * 只按 {@code create_time} 排序时，这两条谁先谁后是【数据库不保证】的。
     * 加 {@code id}（自增主键）作为第二排序键，顺序才稳定。
     * <p>
     * 这是"看起来能跑、偶尔顺序错乱"的典型隐患，靠肉眼测不出来。
     *
     * @param conversationId 已经过归属校验的会话 id
     */
    public PageResult<MessageItem> listMessages(String conversationId, int page, int size) {
        int safeSize = normalizeSize(size);

        Page<ChatMessage> paging = new Page<>(page, safeSize);
        LambdaQueryWrapper<ChatMessage> wrapper = new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getConversationId, conversationId)
                .orderByAsc(ChatMessage::getCreateTime)
                .orderByAsc(ChatMessage::getId);

        Page<ChatMessage> result = messageMapper.selectPage(paging, wrapper);

        List<MessageItem> items = result.getRecords().stream()
                .map(m -> new MessageItem(
                        m.getId(),
                        m.getRole(),
                        m.getContent(),
                        m.getPromptTokens(),
                        m.getCompletionTokens(),
                        m.getTotalTokens(),
                        m.getCreateTime()))
                .toList();

        return new PageResult<>(items, result.getTotal(), result.getCurrent(),
                result.getSize(), result.getPages());
    }

    /**
     * 把客户端传来的 size 收敛到合法范围。
     * <p>
     * ⚠️ 为什么在 Service 里再兜一次，而不是只靠 Controller 的参数校验：
     * 参数校验（@Min/@Max）只在走 HTTP 时生效；Service 是公开方法，
     * 将来被定时任务、其他服务、测试代码调用时，校验不会执行。
     * 【关键约束应该放在最内层】，外层校验只是给用户更友好的提示。
     */
    private int normalizeSize(int size) {
        if (size < 1) {
            return 20;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
