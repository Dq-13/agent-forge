package com.agentforge.mapper;

import com.agentforge.entity.ChatMessage;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

/**
 * 消息归档 Mapper。
 * <p>
 * 只用 MyBatis-Plus 的通用 CRUD（insert / selectList / selectPage），
 * 没有自定义 SQL，所以接口是空的。
 * <p>
 * ⚠️ 类名是 {@code ChatMessage} 而不是 {@code Message}：
 * Spring AI 自带 {@code org.springframework.ai.chat.messages.Message}，
 * 两边都叫 Message 会导致 import 时必须写全限定名，容易出错。
 * 表名通过 {@code @TableName("message")} 映射，实体名可以和表名不同。
 */
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {
}
