package com.agentforge.service;

import com.agentforge.common.BusinessException;
import com.agentforge.config.LoginLimitProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link LoginAttemptService} 的单元测试。
 * <p>
 * ⚠️ 为什么用 Mock 而不是连真 Redis：
 * <ul>
 *   <li><b>快</b>：毫秒级，不依赖外部进程</li>
 *   <li><b>能构造极端场景</b>：比如"Redis 里存了个非数字的值"，
 *       真实 Redis 很难造出来，但这正是需要防御的分支</li>
 *   <li><b>CI 里不需要起 Redis</b></li>
 * </ul>
 * 代价：验不了"INCR 真的是原子"这类 Redis 语义 —— 但那属于 Redis 自己的责任，
 * 不是本类的责任。**测自己写的逻辑，不测框架和中间件。**
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("登录失败限流")
class LoginAttemptServiceTest {

    private static final String USERNAME = "testuser";
    private static final String KEY = "login:fail:" + USERNAME;

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private ValueOperations<String, String> valueOps;

    private LoginLimitProperties props;
    private LoginAttemptService service;

    @BeforeEach
    void setUp() {
        props = new LoginLimitProperties();
        // ⚠️ 故意让两个 TTL 取不同值：
        //    默认都是 900 秒，verify(expire(KEY, Duration.ofSeconds(900))) 就无法区分
        //    "设的是统计窗口" 还是 "设的是锁定时长" —— 测不出真正的行为差异。
        props.setMaxFailures(5);
        props.setWindowSeconds(60);
        props.setLockSeconds(300);
        service = new LoginAttemptService(redis, props);
    }

    // ==================== checkNotLocked ====================

    @Test
    @DisplayName("没有失败记录时放行")
    void 无记录时放行() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(KEY)).thenReturn(null);

        assertThatCode(() -> service.checkNotLocked(USERNAME)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("失败次数未达上限时放行")
    void 未达上限时放行() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(KEY)).thenReturn("4");        // 上限是 5，4 次还没锁

        assertThatCode(() -> service.checkNotLocked(USERNAME)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("达到上限时抛 429，且提示里带真实剩余秒数")
    void 达到上限时抛429() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(KEY)).thenReturn("5");
        when(redis.getExpire(KEY, TimeUnit.SECONDS)).thenReturn(120L);

        assertThatThrownBy(() -> service.checkNotLocked(USERNAME))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(429))
                // 关键：提示里的秒数必须来自 Redis 的真实 TTL，不是写死的配置值
                .hasMessageContaining("120");
    }

    @Test
    @DisplayName("计数被污染成非数字时放行，不把所有人锁死")
    void 计数非数字时放行() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(KEY)).thenReturn("not-a-number");

        // ⚠️ 这个分支很反直觉：明明"有记录"却放行。
        //    理由是 —— 值被污染说明是我们自己的 bug 或外部误写，
        //    此时把用户放进去比把所有人锁在门外更安全（fail-open 的取舍）。
        assertThatCode(() -> service.checkNotLocked(USERNAME)).doesNotThrowAnyException();
    }

    // ==================== onFailure ====================

    @Test
    @DisplayName("第一次失败时设置【统计窗口】TTL，而不是锁定时长")
    void 首次失败设窗口TTL() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(KEY)).thenReturn(1L);

        service.onFailure(USERNAME);

        verify(redis).expire(KEY, Duration.ofSeconds(props.getWindowSeconds()));
        verify(redis, never()).expire(KEY, Duration.ofSeconds(props.getLockSeconds()));
    }

    @Test
    @DisplayName("非第一次失败时【不】续期，避免窗口被无限延长")
    void 非首次失败不续期() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(KEY)).thenReturn(2L);

        service.onFailure(USERNAME);

        // ⚠️ 这是本类最重要的一条不变量：
        //    如果每次都 expire，攻击者每分钟试 4 次就能让 key 永不过期，
        //    "15 分钟窗口"变成"永久累计"，正常用户会被历史手滑拖累。
        verify(redis, never()).expire(KEY, Duration.ofSeconds(props.getWindowSeconds()));
        verify(redis, never()).expire(KEY, Duration.ofSeconds(props.getLockSeconds()));
    }

    @Test
    @DisplayName("达到上限时把 TTL 改成【锁定时长】")
    void 达到上限改锁定时长() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(KEY)).thenReturn(5L);

        service.onFailure(USERNAME);

        verify(redis).expire(KEY, Duration.ofSeconds(props.getLockSeconds()));
        // 不是窗口时长 —— 从触发锁定这一刻起重新计时
        verify(redis, never()).expire(KEY, Duration.ofSeconds(props.getWindowSeconds()));
    }

    @Test
    @DisplayName("INCR 返回 null 时不抛异常（Redis 异常不能阻断登录流程）")
    void increment返回null时不抛异常() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(KEY)).thenReturn(null);

        assertThatCode(() -> service.onFailure(USERNAME)).doesNotThrowAnyException();
        verify(redis, never()).expire(KEY, Duration.ofSeconds(props.getWindowSeconds()));
    }

    // ==================== onSuccess ====================

    @Test
    @DisplayName("登录成功后删除计数 key")
    void 成功时删除计数() {
        service.onSuccess(USERNAME);
        verify(redis).delete(KEY);
    }
}
