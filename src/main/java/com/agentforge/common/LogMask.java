package com.agentforge.common;

/**
 * 日志脱敏工具。
 * <p>
 * ⚠️ 为什么需要它：{@code conversationId} 形如 {@code u1:6cafdc622a4e497ab655952a2dcd2262}，
 * 它是"数据定位符" —— 拿到它就能定位到某个用户的某段对话。
 * <p>
 * 日志和业务数据的安全等级不同：日志往往会被集中收集、跨机器传输、长期留存，
 * 甚至被第三方日志平台读取。所以【最小必要原则】：日志里只保留定位问题所需的部分，
 * 不需要完整 id。
 * <p>
 * ⚠️ 要说清楚它【不是】什么：它不是密码，泄露了不能直接登录（伪造 token 需要密钥）。
 * 所以这是"数据最小化"的工程习惯，不是"高危漏洞修补"。把它当成漏洞去讲反而显得不懂风险分级。
 * <p>
 * ⚠️ 保留前 8 位 + 总长度，是为了让排障仍然可用：
 * <ul>
 *   <li>前 8 位里含 {@code u1:} 前缀，能看出属于哪个用户</li>
 *   <li>同一次会话的多条日志，前缀相同 → 仍然可以用 grep 串起来</li>
 *   <li>带上总长度，能区分"同一个前缀但不同会话"的情况</li>
 * </ul>
 * 如果只打 {@code ***}，日志就失去了串联能力，等于没打。
 */
public final class LogMask {

    /**
     * 保留的字符数。
     * <p>
     * ⚠️ 为什么是 8：{@code u1:} + UUID 前 5 位，足够在一次排障中区分不同会话，
     * 又不足以还原完整的 32 位 UUID。
     */
    private static final int KEEP_CHARS = 8;

    private LogMask() {
        // 工具类不允许实例化
    }

    /**
     * 脱敏会话 id。
     * <p>
     * 示例：{@code u1:6cafdc622a4e497ab655952a2dcd2262} → {@code u1:6cafd***(35)}
     *
     * @param id 原始 id，可为 null
     * @return 脱敏后的字符串；null 原样返回字符串 "null"
     */
    public static String id(String id) {
        if (id == null) {
            return "null";
        }
        if (id.length() <= KEEP_CHARS) {
            // 太短的一律全遮，避免"遮了等于没遮"
            return "***(len=" + id.length() + ")";
        }
        return id.substring(0, KEEP_CHARS) + "***(len=" + id.length() + ")";
    }
}
