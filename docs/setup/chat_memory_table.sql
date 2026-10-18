-- ============================================================================
--  Spring AI 对话记忆表
--
--  用途：spring-ai-starter-model-chat-memory-repository-jdbc 的存储表。
--        ChatMemory 把每一轮对话的 user/assistant 消息存进这里，
--        下次同一个 conversationId 的请求就能读到历史上下文。
--
--  ⚠️ 为什么不用 initialize-schema=always 让应用自动建表：
--     应用账号 agentforge_app 只有 DML 权限（最小权限原则），没有 DDL 权限。
--     所以表由 root 手动创建，应用只读写。见 application.yaml 里的说明。
--
--  ⚠️ 为什么 conversation_id 是 VARCHAR(64) 而不是官方的 VARCHAR(36)：
--     官方脚本（jar 内 schema-mysql.sql）定义的是 VARCHAR(36)，
--     但本项目的会话 id 格式是 "u{userId}:{uuid去横线}"，例如：
--         u1:3f2a9c1e5b7d4a8f9c0e1d2b3a4f5e6d
--     前缀 "u1:" 占 3 字符，uuid 去横线后 32 字符，共 35 字符 ——
--     如果 userId 变成 6 位数，前缀占 8 字符，共 40 字符，就超过 36 了。
--     所以这里放宽到 64，留足余量。
--
--  执行方式：
--     mysql -uroot -p --default-character-set=utf8mb4 < docs/setup/chat_memory_table.sql
-- ============================================================================

CREATE TABLE IF NOT EXISTS `SPRING_AI_CHAT_MEMORY`
(
    `conversation_id` VARCHAR(64) NOT NULL COMMENT '会话 id，格式 u{userId}:{uuid}',
    `content`         TEXT        NOT NULL COMMENT '消息正文',
    `type`            ENUM ('USER','ASSISTANT','SYSTEM','TOOL') NOT NULL COMMENT '消息角色',
    `timestamp`       TIMESTAMP   NOT NULL COMMENT '消息创建时间，用于升序还原对话顺序',

    INDEX `SPRING_AI_CHAT_MEMORY_CONVERSATION_ID_TIMESTAMP_IDX` (`conversation_id`, `timestamp`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='Spring AI 对话记忆（多轮上下文）';
