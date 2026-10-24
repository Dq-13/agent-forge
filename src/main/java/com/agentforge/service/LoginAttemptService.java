package com.agentforge.service;

import com.agentforge.common.BusinessException;
import com.agentforge.config.LoginLimitProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 登录失败次数限流 —— 防暴力破解。
 * <p>
 * <b>为什么需要它</b>：登录接口原本没有任何频率限制，攻击者可以用字典无限次尝试密码。
 * 一个 6 位数字密码只有 100 万种组合，脚本几分钟就能跑完。
 *
 * <h3>⚠️ 为什么用 Redis 而不是内存 Map</h3>
 * <ul>
 *   <li><b>多实例共享</b>：内存 Map 在集群里各算各的，攻击者轮询到不同实例就绕过了</li>
 *   <li><b>自动过期</b>：Redis 的 TTL 天然就是"统计窗口"，不用自己写定时清理</li>
 *   <li><b>原子计数</b>：INCR 是单线程原子操作，并发下不会少算</li>
 * </ul>
 *
 * <h3>⚠️ 为什么用 StringRedisTemplate 而不是项目里的 RedisTemplate&lt;String, Object&gt;</h3>
 * INCR 命令要求 Redis 里存的是【字符串形式的数字】。
 * 项目里那个 RedisTemplate 配的是 Jackson 序列化器，写进去的是 JSON（带引号），
 * INCR 会直接报错 "value is not an integer or out of range"。
 * StringRedisTemplate 用 String 序列化器，正好匹配 INCR 的语义。
 * <p>
 * 一句话：<b>存对象用 RedisTemplate，做计数用 StringRedisTemplate。</b>
 *
 * <h3>⚠️ 这个方案防不住什么（必须知道）</h3>
 * <ul>
 *   <li><b>撞库时换用户名</b>：按用户名计数，攻击者用一个密码试 10 万个用户名，
 *       每个用户名只失败 1 次，永远不会触发上限。
 *       要防这个必须加"按 IP 计数"。</li>
 *   <li><b>恶意锁定他人账号</b>：攻击者故意用受害者的用户名失败 5 次，
 *       就能把受害者锁在外面。这是按用户名限流的固有代价。</li>
 * </ul>
 */
@Slf4j
@Service
public class LoginAttemptService {

    /**
     * Redis key 前缀。
     * <p>
     * 完整 key 形如 {@code login:fail:testuser}。
     * 用冒号分层的命名是 Redis 的通用约定，便于 {@code SCAN login:fail:*} 统计。
     */
    private static final String KEY_PREFIX = "login:fail:";

    private final StringRedisTemplate redis;
    private final LoginLimitProperties props;

    public LoginAttemptService(StringRedisTemplate redis, LoginLimitProperties props) {
        this.redis = redis;
        this.props = props;
    }

    /**
     * 检查该用户名是否已被锁定。
     * <p>
     * ⚠️ 必须在【校验密码之前】调用，理由有两个：
     * <ol>
     *   <li><b>拦截要早</b>：已经锁定了还去查库、还去算 BCrypt，是白白消耗资源</li>
     *   <li><b>BCrypt 很贵</b>：一次校验约 50~100ms（这是它防爆破的本钱），
     *       如果攻击者能在锁定期继续触发 BCrypt，就变成了"用登录接口打我们的 CPU"</li>
     * </ol>
     *
     * @throws BusinessException 429（HTTP 429 Too Many Requests），带剩余锁定秒数
     */
    public void checkNotLocked(String username) {
        String value = redis.opsForValue().get(buildKey(username));
        if (value == null) {
            return;
        }

        int failures;
        try {
            failures = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            // 理论上不会发生（这个 key 只有本类在写）。
            // 真发生了说明 key 被别的逻辑污染了，宁可放行也不要让所有用户都登不进来。
            log.warn("登录失败计数的值不是数字，忽略：username={}, value={}", username, value);
            return;
        }

        if (failures < props.getMaxFailures()) {
            return;
        }

        // 取剩余锁定时间，给用户一个明确的等待提示
        Long remainSeconds = redis.getExpire(buildKey(username), TimeUnit.SECONDS);
        long remain = (remainSeconds == null || remainSeconds < 0)
                ? props.getLockSeconds()
                : remainSeconds;

        log.warn("登录被限流拦截：username={}, 已失败次数={}, 剩余锁定={}秒", username, failures, remain);

        // ⚠️ 回 429 而不是 401：
        //    401 = "凭据不对"，429 = "请求太频繁"，语义不同，前端处理方式也不同
        //    （401 让用户改密码，429 让用户等一等）。
        //    而且 429 不会和"密码错误"混在一起，运维监控里能单独统计这类请求。
        throw new BusinessException(429, "登录尝试过于频繁，请在 " + remain + " 秒后重试");
    }

    /**
     * 记录一次登录失败。
     * <p>
     * ⚠️ 两个 TTL 的作用不同，别搞混：
     * <ul>
     *   <li>第一次失败时设 {@code windowSeconds}：这是"统计窗口"，
     *       窗口内累计失败达到上限才锁</li>
     *   <li>达到上限时改成 {@code lockSeconds}：这是"锁定时长"，
     *       从触发锁定那一刻开始重新计时</li>
     * </ul>
     */
    public void onFailure(String username) {
        String key = buildKey(username);

        // ⚠️ INCR 是原子操作，并发下每个请求都能拿到唯一且递增的值，
        //    不会出现"两个请求都读到 4、都写成 5"的丢失更新。
        Long count = redis.opsForValue().increment(key);
        if (count == null) {
            log.warn("Redis INCR 返回 null，本次失败未计数：username={}", username);
            return;
        }

        if (count == 1L) {
            // ⚠️ 只在【第一次】失败时设置窗口 TTL。
            //    如果每次失败都重新 EXPIRE，计数窗口会被无限续期 ——
            //    攻击者每分钟试 4 次就能让这个 key 永不过期，
            //    "15 分钟窗口"就变成了"永久累计"，正常用户会被永久拖累。
            redis.expire(key, Duration.ofSeconds(props.getWindowSeconds()));
        }

        if (count >= props.getMaxFailures()) {
            // 达到上限：把 TTL 换成锁定时长，从这一刻开始计时
            redis.expire(key, Duration.ofSeconds(props.getLockSeconds()));
            log.warn("登录失败次数达到上限，账号已锁定：username={}, 失败次数={}", username, count);
        }
    }

    /**
     * 登录成功后清除失败计数。
     * <p>
     * ⚠️ 为什么要清：用户手滑几次后成功登录，说明他是账号主人。
     * 如果不清，他以后每次手滑都在往"旧账"上叠加，很容易被莫名锁定。
     * <p>
     * ⚠️ 但注意：这只在【登录成功】时清。锁定期间用户根本进不来，
     * 所以锁定的账号无法通过"成功登录"来解锁 —— 这是有意的。
     */
    public void onSuccess(String username) {
        redis.delete(buildKey(username));
    }

    private String buildKey(String username) {
        return KEY_PREFIX + username;
    }
}
