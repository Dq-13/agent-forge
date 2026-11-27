package com.agentforge.service;

import com.agentforge.common.LogMask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 会话墓碑服务 —— 记录"这个会话已经被删除了"。
 * <p>
 * <b>它解决的问题</b>：
 * 删除会话时，归档（conversation / message）和记忆（SPRING_AI_CHAT_MEMORY）是两个独立的存储，
 * 没有共同事务。如果归档删成功、记忆清除失败，那 20 条消息会留在记忆表里 ——
 * 由于 {@code resolveConversationId} 只校验前缀、不校验"会话是否存在"，
 * 只要有人继续用那个旧 conversationId，残留的记忆就会被读出来传给模型，
 * 于是用户看到的和模型记得的对不上：**用户以为删了，AI 还记得**。
 * <p>
 * <b>思路</b>：删除不只是删数据，还要让那个标识失效。
 * 删除成功后在 Redis 记一个墓碑 key，之后任何带该 conversationId 的请求
 * 都在归属校验这一层就被拒绝（404），残留记忆永远不会被读到。
 * <p>
 * ⚠️ 为什么用 Redis 而不是查 conversation 表：
 * 校验发生在【每个带 conversationId 的请求】上，查库太贵；
 * 墓碑只有一次 GET，和黑名单、令牌版本号是同一套思路。
 * <p>
 * ⚠️ 为什么要有 TTL（不能永久）：
 * Redis 不是业务数据的归档地。删除是低频操作、每个 key 只有几字节，
 * 所以 TTL 取得比较长（见 {@link #TOMBSTONE_TTL}），但它终究会过期。
 * <p>
 * ⚠️ 这是【近似方案】，要诚实地说清它的边界：
 * 墓碑过期之后，如果残留的记忆行还在、且有人翻出了旧 conversationId，
 * 理论上又能读到 —— 严格的做法是给 conversation 表加软删除标记
 * （删除时只置 deleted=1、不物理删除），让"是否存在"变成永久的判断依据。
 * 当前项目对归档表选择了物理删除，所以只能退而用 Redis 墓碑近似。
 */
@Slf4j
@Service
public class ConversationTombstoneService {

    /**
     * 墓碑 key 前缀，形如 {@code del:conv:u1:abc123}。
     */
    private static final String KEY_PREFIX = "del:conv:";

    /**
     * 墓碑有效期。
     * <p>
     * ⚠️ 选择依据：这是一个"用户可能还以为会话存在"的时间窗口。
     * 删除是低频操作、每个 key 几字节，所以取得偏长；
     * 但它不是永久方案（见类注释里的边界说明）。
     */
    private static final Duration TOMBSTONE_TTL = Duration.ofDays(180);

    private final StringRedisTemplate redis;

    public ConversationTombstoneService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 标记某个会话已删除。必须在归档删除成功之后调用。
     */
    public void markDeleted(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        redis.opsForValue().set(buildKey(conversationId), "1", TOMBSTONE_TTL);
        log.info("已记录会话墓碑：conversationId={}, TTL={}天", LogMask.id(conversationId), TOMBSTONE_TTL.toDays());
    }

    /**
     * 该会话是否已被删除。
     */
    public boolean isDeleted(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redis.hasKey(buildKey(conversationId)));
    }

    private String buildKey(String conversationId) {
        return KEY_PREFIX + conversationId;
    }
}
