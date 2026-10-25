package com.agentforge.service;

import com.agentforge.common.BusinessException;
import com.agentforge.entity.User;
import com.agentforge.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserService#login} 的单元测试。
 * <p>
 * 重点测的是**行为契约**，不是 happy path：
 * <ul>
 *   <li>两种失败必须给出完全一致的外部表现（防用户名枚举）</li>
 *   <li>两种失败都必须计入限流（否则又能通过"是否被锁"反推用户名存在性）</li>
 *   <li>锁定检查必须在查库之前（否则 BCrypt 会成为免费的 CPU 压测入口）</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("登录")
class UserServiceTest {

    private static final String USERNAME = "testuser";
    private static final String PASSWORD = "Test@123456";
    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuv";

    @Mock
    private UserMapper userMapper;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private LoginAttemptService loginAttemptService;
    @Mock
    private TokenVersionService tokenVersionService;

    private UserService userService;

    @BeforeEach
    void setUp() {
        userService = new UserService(userMapper, passwordEncoder, loginAttemptService, tokenVersionService);
    }

    private User existingUser() {
        User u = new User();
        u.setId(1L);
        u.setUsername(USERNAME);
        u.setPassword(HASH);
        u.setRole("user");
        return u;
    }

    @Test
    @DisplayName("⚠️ 用户不存在与密码错误必须给出【完全一致】的提示和错误码")
    void 两种失败的外部表现必须一致() {
        // 场景 A：用户不存在
        when(userMapper.selectOne(any())).thenReturn(null);
        BusinessException notFound =
                catchThrowableOfType(() -> userService.login(USERNAME, PASSWORD), BusinessException.class);

        // 场景 B：用户存在但密码错误
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);
        BusinessException wrongPassword =
                catchThrowableOfType(() -> userService.login(USERNAME, PASSWORD), BusinessException.class);

        assertThat(notFound).isNotNull();
        assertThat(wrongPassword).isNotNull();

        // ⚠️ 这三条断言就是这个测试的全部价值：
        //    只要有人给其中一条分支改成"用户不存在"或不同错误码，它立刻失败。
        assertThat(notFound.getMessage()).isEqualTo(wrongPassword.getMessage());
        assertThat(notFound.getCode()).isEqualTo(wrongPassword.getCode());
        assertThat(notFound.getCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("⚠️ 用户不存在也要计入失败次数（否则能通过“是否被锁”反推用户名存在）")
    void 用户不存在也计入失败次数() {
        when(userMapper.selectOne(any())).thenReturn(null);

        catchThrowableOfType(() -> userService.login(USERNAME, PASSWORD), BusinessException.class);

        verify(loginAttemptService).onFailure(USERNAME);
        verify(loginAttemptService, never()).onSuccess(USERNAME);
    }

    @Test
    @DisplayName("密码错误计入失败次数")
    void 密码错误计入失败次数() {
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        catchThrowableOfType(() -> userService.login(USERNAME, PASSWORD), BusinessException.class);

        verify(loginAttemptService).onFailure(USERNAME);
        verify(loginAttemptService, never()).onSuccess(USERNAME);
    }

    @Test
    @DisplayName("登录成功后清除失败计数")
    void 登录成功清除计数() {
        when(userMapper.selectOne(any())).thenReturn(existingUser());
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(true);

        User result = userService.login(USERNAME, PASSWORD);

        assertThat(result.getId()).isEqualTo(1L);
        verify(loginAttemptService).onSuccess(USERNAME);
        verify(loginAttemptService, never()).onFailure(USERNAME);
    }

    @Test
    @DisplayName("⚠️ 已被锁定时不应该再查库（BCrypt 是 50~100ms 的 CPU 开销）")
    void 被锁定时不查库() {
        doThrow(new BusinessException(429, "登录尝试过于频繁"))
                .when(loginAttemptService).checkNotLocked(USERNAME);

        BusinessException e =
                catchThrowableOfType(() -> userService.login(USERNAME, PASSWORD), BusinessException.class);

        assertThat(e.getCode()).isEqualTo(429);

        // ⚠️ 这两条断言是"拦截要早"的证明：
        //    锁定期间连数据库都不碰、BCrypt 也不算。
        //    否则攻击者就找到一个用登录接口打我们 CPU 的免费压测入口。
        verify(userMapper, never()).selectOne(any());
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }
}
