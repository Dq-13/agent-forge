-- ============================================================
--  会话归档表
--
--  ⚠️ 为什么需要这两张表（已有 spring_ai_chat_memory 了）：
--     spring_ai_chat_memory 是给【模型】用的上下文窗口，
--     只保留最近 20 条，超出的会被物理删除。
--     它不能当"完整历史记录"用 —— 用户看不到 10 轮之前的内容。
--
--     这两张表是给【人】看的归档，全量保留、永久存储。
--     两者同时写入，职责分离。
-- ============================================================

CREATE TABLE IF NOT EXISTS `conversation`
(
    `id`          VARCHAR(64)  NOT NULL COMMENT '会话 id，格式 u{userId}:{uuid}',
    `user_id`     BIGINT       NOT NULL COMMENT '所属用户，取自 JWT，不信任客户端',
    `title`       VARCHAR(100) NULL COMMENT '会话标题，取首条用户消息的前 100 字符',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    -- 会话列表按"最近活跃"倒序查，这个索引直接支持
    KEY `idx_user_update` (`user_id`, `update_time` DESC)
    ) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci COMMENT ='会话（归档，给用户看）';

CREATE TABLE IF NOT EXISTS `message`
(
    `id`               BIGINT      NOT NULL AUTO_INCREMENT,
    `conversation_id`  VARCHAR(64) NOT NULL COMMENT '所属会话',
    `role`             VARCHAR(16) NOT NULL COMMENT 'user / assistant',
    `content`          TEXT        NOT NULL COMMENT '消息正文',
    -- 用量只在 assistant 行上有值，user 行为 NULL
    `prompt_tokens`     INT NULL COMMENT '输入 token（含 system 提示词 + 历史）',
    `completion_tokens` INT NULL COMMENT '输出 token',
    `total_tokens`      INT NULL,
    `create_time`      DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    -- 按会话查消息，按时间升序
    KEY `idx_conv_time` (`conversation_id`, `create_time`),
    -- ⚠️ 和 user 表的 chk_user_role 同思路：应用层可能写错，数据库层兜底
    --    验证方式：INSERT 一条 role='admin' 应该报 ERROR 3819
    CONSTRAINT `chk_message_role` CHECK (`role` IN ('user', 'assistant'))
    ) ENGINE = InnoDB
    DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci COMMENT ='消息（归档，给用户看）';
