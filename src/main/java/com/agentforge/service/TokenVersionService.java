package com.agentforge.service;

import com.agentforge.mapper.UserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 令牌版本号服务 —— 支持「改密码后旧 token 立即失效」。
 * <p>
 * <b>要解决的问题</b>：JWT 是无状态的，签发之后服务端无法主动作废。
 * 用户改了密码（或账号疑似被盗），攻击者手里那个还没过期的 token 仍然能继续用 2 小时。
 *
 * <b>实现思路</b>：给每个用户维护一个整数版本号
 * <ul>
 *   <li>签发 token 时把当前版本号写进 payload（claim {@code tv}）</li>
 *   <li>每次请求校验 token 里的 {@code tv} 是否等于库里的当前值</li>
 *   <li>改密码时执行 {@code token_version = token_version + 1}
 *       → 该用户之前签发的【全部】token 立刻失效</li>
 * </ul>
 *
 * <h3>⚠️ 为什么要加 Redis 缓存</h3>
 * 版本号检查发生在<b>每个请求</b>上。如果每次都查 MySQL，
 * 相当于给所有接口加了一次数据库往返 —— 这是不可接受的。
 * <p>
 * 缓存之后：命中缓存时只有一次 Redis GET（毫秒级以下），
 * 未命中才回查数据库并写回缓存。
 *
 * <h3>⚠️ 缓存与数据库不一致怎么处理</h3>
 * 改密码时用的是 <b>「先改数据库，再删缓存」</b>，而不是"改数据库 + 更新缓存"：
 * <ul>
 *   <li>删缓存让下一次读自然地从数据库重新加载，不会算出错误的值</li>
 *   <li>如果"更新缓存"，两个并发请求的写入顺序不确定，可能把旧值写回去</li>
 * </ul>
 * 这是缓存一致性里最常用的做法（Cache-Aside + 删除而非更新）。
 *
 * <h3>⚠️ 失败模式的选择</h3>
 * 如果 Redis 不可用，{@link #currentVersion} 会抛异常，被过滤器捕获后
 * <b>视为认证失败（401）</b> —— 这是 <b>fail-closed</b>（宁可拒绝也不放行）。
 * 对于"安全校验"类逻辑，fail-closed 是正确的默认；如果为了可用性放行，
 * 就等于 Redis 一挂，所有人都能用过期/已作废的 token。
 */
@Slf4j
@Service
public class TokenVersionService {

    /**
     * 缓存 key 前缀，形如 {@code user:token_version:1}。
     */
    private static final String KEY_PREFIX = "user:token_version:";

    /**
     * 缓存有效期。
     * <p>
     * ⚠️ 为什么需要 TTL 而不是永久缓存：
     * <ul>
     *   <li>防止"删缓存失败"导致旧值永久驻留</li>
     *   <li>Redis 内存有限，不能无界增长</li>
     * </ul>
     * 24 小时是个折中：够长（命中率高）又够短（异常状态不会永久持续）。
     */
    private static final Duration CACHE_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redis;
    private final UserMapper userMapper;

    public TokenVersionService(StringRedisTemplate redis, UserMapper userMapper) {
        this.redis = redis;
        this.userMapper = userMapper;
    }

    /**
     * 取用户当前的令牌版本号。
     *
     * @return 版本号；用户不存在或已被逻辑删除时返回 {@code null}
     *         （调用方应把 null 视为"认证失败"）
     */
    public Integer currentVersion(Long userId) {
        if (userId == null) {
            return null;
        }

        String key = buildKey(userId);
        String cached = redis.opsForValue().get(key);
        if (cached != null) {
            try {
                return Integer.parseInt(cached);
            } catch (NumberFormatException e) {
                // 缓存被污染：删掉它，走数据库重算。不能因为缓存脏了就把用户拒之门外。
                log.warn("令牌版本缓存值非法，已清除：userId={}, value={}", userId, cached);
                redis.delete(key);
            }
        }

        // ⚠️ 只查 token_version 这一列，不用 selectById：
        //    这里是"每个请求一次"的最热路径（缓存未命中时），
        //    查 1 列比查 8 列省网络传输和对象映射，也不会把密码哈希读进内存。
        Integer version = userMapper.selectTokenVersionById(userId);
        if (version == null) {
            // 用户不存在或已被逻辑删除（SQL 里显式带了 deleted = 0）
            // → 调用方拿到 null，按"认证失败"处理
            return null;
        }

        redis.opsForValue().set(key, String.valueOf(version), CACHE_TTL);
        return version;
    }

    /**
     * 让该用户的版本号缓存失效。
     * <p>
     * ⚠️ 必须在数据库里的 {@code token_version} 已经 +1 之后调用，
     * 否则"删了缓存又被旧值填充"，等于没生效。
     * <p>
     * ⚠️ 为什么是"删除"而不是"写入新值"：
     * 删除后退化为缓存未命中，下一次读必然从数据库取到<b>当前真实值</b>；
     * 而"写入新值"需要调用方自己知道新值是多少，容易算错，也有并发覆盖风险。
     */
    public void invalidate(Long userId) {
        if (userId == null) {
            return;
        }
        redis.delete(buildKey(userId));
        log.debug("已失效令牌版本缓存：userId={}", userId);
    }

    private String buildKey(Long userId) {
        return KEY_PREFIX + userId;
    }
}
