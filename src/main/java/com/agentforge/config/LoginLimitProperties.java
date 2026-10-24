package com.agentforge.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 登录限流配置。
 * <p>
 * ⚠️ 为什么做成配置类而不是写死常量：
 * 这三个数字是【业务策略】，不是技术常量。真实项目里它们会随运营调整：
 * 上线初期放宽（怕误伤用户），被攻击时临时收紧。写死在代码里就等于改一次要重新发版。
 * <p>
 * ⚠️ 为什么给默认值：
 * 即使 application.yaml 漏配，也有可用的安全基线（fail-safe 到"有保护"而不是"完全没保护"）。
 * 这和 api-key 那种"不给默认值、缺了就启动失败"不同 ——
 * 那里漏配是"功能不可用"，这里漏配是"安全能力退化"，后者更危险，所以要兜住。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "security.login-limit")
public class LoginLimitProperties {

    /**
     * 允许的连续失败次数上限。
     * <p>
     * 为什么是 5：
     * - 太小（如 3）→ 正常用户打错两次密码就可能被锁，体验差
     * - 太大（如 20）→ 给了攻击者足够的爆破次数，配合常见弱口令字典容易命中
     * - 5 是"允许手滑几次 + 不足以试出弱口令"的折中
     */
    private int maxFailures = 5;

    /**
     * 失败计数的统计窗口（秒）。超过这个时间没有新的失败，计数自动清零。
     * <p>
     * 为什么是 900（15 分钟）：
     * 太短（如 60 秒）→ 攻击者只要放慢到每分钟 4 次就能无限尝试
     * 太长（如 24 小时）→ 一次手滑积累的计数影响太久
     */
    private int windowSeconds = 900;

    /**
     * 触发上限后的锁定时长（秒）。
     * <p>
     * 为什么和 windowSeconds 一样是 900：
     * 锁定时间不是"惩罚"，而是"把暴力破解的速率压到不可行"。
     * 5 次 / 15 分钟 = 每小时最多 20 次尝试，
     * 对 8 位以上、含大小写数字符号的密码来说，这个速率需要几百年。
     */
    private int lockSeconds = 900;
}
