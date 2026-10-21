package com.agentforge.mapper;

import com.agentforge.entity.Conversation;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

/**
 * 会话归档 Mapper。
 * <p>
 * ⚠️ 不需要加 {@code @Mapper} 注解 —— 启动类上已经有
 * {@code @MapperScan("com.agentforge.mapper")}，会扫描这个包下所有接口。
 * 重复加注解不会出错，但会造成"有两个地方在管"的困惑。
 */
public interface ConversationMapper extends BaseMapper<Conversation> {

    /**
     * 会话存在则只刷新 update_time，不存在则插入。
     * <p>
     * ⚠️ 为什么用 {@code INSERT ... ON DUPLICATE KEY UPDATE} 而不是"先查后写"：
     * <pre>
     * 先查后写（不安全）：
     *   请求A: selectById(id) → null
     *   请求B: selectById(id) → null          ← 两个都认为不存在
     *   请求A: insert → 成功
     *   请求B: insert → 💥 主键冲突
     *
     * upsert（安全）：
     *   由数据库在一条语句里原子地决定"插入还是更新"
     * </pre>
     * 这和第 1 步"注册查重挡不住并发，唯一索引才是真防线"是同一个道理。
     *
     * @param id     会话 id（含 u{userId}: 前缀）
     * @param userId 所属用户
     * @param title  会话标题（只在首次插入时生效，后续更新不覆盖）
     * @return 受影响行数：插入返回 1，更新返回 2（MySQL 的约定），未变化返回 0
     */
    @Insert("""
            INSERT INTO conversation (id, user_id, title)
            VALUES (#{id}, #{userId}, #{title})
            ON DUPLICATE KEY UPDATE update_time = CURRENT_TIMESTAMP
            """)
    int upsert(@Param("id") String id,
               @Param("userId") Long userId,
               @Param("title") String title);
}
