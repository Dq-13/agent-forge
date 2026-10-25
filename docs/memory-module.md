# 对话记忆模块 · 实现说明

> 本文档说明 agent-forge 记忆模块的设计与实现：为什么需要这些类、每个类的职责、以及关键取舍。
> 适合作为代码阅读的导览，也适合准备面试时的复习材料。

---

## 一、整体结构

```
                     ┌──────────────────────────────┐
   POST /agent/chat  │  AgentController             │
   POST .../stream   │    ├─ 同步对话               │
   GET  .../conv...  │    ├─ 流式对话（SSE）        │
   DEL  .../conv...  │    ├─ 会话列表 / 消息列表    │
                     │    └─ 删除会话               │
                     └───────┬──────────────┬───────┘
                             │              │
                  写：ArchiveService   读：QueryService
                             │              │
                     ┌───────┴──────────────┴───────┐
                     │  conversation / message 表   │  ← 全量归档（给人看）
                     └──────────────────────────────┘

                     ┌──────────────────────────────┐
                     │  spring_ai_chat_memory 表    │  ← 窗口 20 条（给模型看）
                     │  由 MessageChatMemoryAdvisor │
                     │  自动读写，会物理删除旧消息   │
                     └──────────────────────────────┘
```

**核心区分**：`spring_ai_chat_memory` 是「给模型的上下文窗口」（只留 20 条、会淘汰）；
`conversation` + `message` 是「给人看的历史归档」（全量、永久）。

两张表同时写入、互不干扰。**不能只保留窗口表** —— 因为它会删数据，
用户在 10 轮之后就看不到自己的历史了（不是"不显示"，是真的没了）。

---

## 二、数据模型

```
user                      用户
 │ 1:N
 ▼
conversation              会话元信息：id(u1:xxx) / user_id / title / 时间
 │ 1:N
 ▼
message                   单条消息：conversation_id / role / content / token 用量 / 时间

spring_ai_chat_memory     框架表：conversation_id / content / type / timestamp（窗口 20 条）
```

### 为什么 conversation 和 message 要分两张表

会话与消息是 **1:N**。合成一张表会带来四个问题：

| 问题 | 说明 |
|---|---|
| **数据重复** | `user_id` / `title` 会在每条消息上重复存；改标题要 UPDATE N 行 |
| **会话列表查不了** | 得 `GROUP BY conversation_id` + `MAX(create_time)`，要扫全部消息 |
| **"最后活跃时间"没有单一来源** | 只能每次聚合计算；而拆表后只需 `UPDATE 1 行` |
| **无法承载会话级属性** | 置顶、归档、重命名、空会话——单表都做不到 |

**本质**：拆表把「会话」从"一组消息之间的关系"提升为一个「可独立存在、独立变化、
可承载规则的实体」——也就是建模意义上的**抽象**。

### 两张表的索引各服务什么查询

| 表 | 索引 | 服务的查询 |
|---|---|---|
| `conversation` | `idx_user_update (user_id, update_time)` | 会话列表：按用户过滤 + 按活跃排序 |
| `message` | `idx_conv_time (conversation_id, create_time)` | 消息列表：按会话过滤 + 按时间排序 |

### 建表脚本

| 脚本 | 内容 |
|---|---|
| `docs/setup/conversation_tables.sql` | `conversation` + `message`，含 `chk_message_role` 约束 |
| `docs/setup/chat_memory_table.sql` | `SPRING_AI_CHAT_MEMORY`，`conversation_id` 放宽到 `VARCHAR(64)` |

> ⚠️ 建表由运维用 root 执行。应用账号 `agentforge_app` 只有 DML 权限，
> 这是最小权限原则：**应用账号不应该有建表能力**。

---

## 三、类清单与职责

### 数据结构（实体 / DTO）

| 类 | 职责 | 关键点 |
|---|---|---|
| `entity/Conversation` | `conversation` 表映射 | `@TableId(type = IdType.INPUT)` —— 主键是 `u1:abc123` 字符串，不是自增 |
| `entity/ChatMessage` | `message` 表映射 | 类名不能叫 `Message`（撞 Spring AI 的类），用 `@TableName("message")` 映射 |
| `common/PageResult<T>` | 分页结果包装 | 不返回 `Page<T>`，避免暴露 `orders`/`countId` 等内部字段 |
| `dto/ConversationSummary` | 会话列表项 | 不带 `userId`（内部字段） |
| `dto/MessageItem` | 消息项 | 带 token 用量，前端可直接展示成本 |

**共同原则**：**实体是数据库的形状，DTO 是接口的形状，两者永不混用。**

### 写入链路

| 类 | 职责 |
|---|---|
| `mapper/ConversationMapper` | 比通用 Mapper 多一个 `upsert`（原子建/更新） |
| `mapper/ChatMessageMapper` | 空接口，只用通用 CRUD |
| `service/ConversationArchiveService` | 归档一轮对话、删除会话、生成标题 |

### 读取链路

| 类 | 职责 |
|---|---|
| `service/ConversationQueryService` | 会话列表、消息列表（只读） |

**为什么读写分两个类**：职责单一（读的方法不会误改数据）、可分别加缓存/只读数据源、
测试更容易。不需要完整 CQRS，但"读写两个类"是低成本收益。

---

## 四、关键实现与取舍

### 4.1 归档一轮对话必须在一个事务里

```java
@Transactional(rollbackFor = Exception.class)
public void archiveTurn(String conversationId, Long userId, String title,
                        String userMessage, String assistantMessage,
                        Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    conversationMapper.upsert(conversationId, userId, title);
    // insert user 消息（token 三列留 null）
    // insert assistant 消息（带 token 用量）
}
```

| 决策 | 理由 |
|---|---|
| **要事务** | 三次写是一个整体。中途失败会留下"有问无答"的半截数据 |
| **`rollbackFor = Exception.class` 不能省** | Spring 默认只对 `RuntimeException` 回滚，受检异常不回滚 |
| **用量只记在 assistant 行** | 用量属于"这一次模型回答"，不属于提问 |

### 4.2 `upsert` 而非"先查后写"

```sql
INSERT INTO conversation (id, user_id, title) VALUES (?, ?, ?)
ON DUPLICATE KEY UPDATE update_time = CURRENT_TIMESTAMP
```

"先查后写"在并发下会撞主键：

```
请求A: selectById → null
请求B: selectById → null        ← 两个都认为不存在
请求A: insert → 成功
请求B: insert → 主键冲突
```

这和第 1 步"注册查重挡不住并发，唯一索引才是真防线"是同一个道理：
**判断与写入必须由数据库原子完成。**

**只更新 `update_time` 不动 `title`** —— 标题来自首条消息，不该被后续对话覆盖。

### 4.3 三种失败策略（体现设计意识）

| 操作 | 策略 | 理由 |
|---|---|---|
| **归档** | 吞异常 + `log.error` | 归档是附加能力；用户核心诉求是拿到回答，**次要失败不该压垮主功能** |
| **删除会话** | **不吞，抛出** | 只清了记忆、归档还在 → 用户看到会话"复活"，**比报错更糟** |
| **流式出错** | **完全不写归档** | 否则出现"一问半答"，用户分不清是模型没说完还是系统中断 |

> **判断标准：这个失败会不会让用户的核心诉求落空？不会 → 吞；会 → 抛。**
> 但吞的时候必须 `log.error`，否则长期失败无人知晓（用户会先发现"我的历史少了"）。

### 4.4 消息排序必须加主键兜底

```java
.orderByAsc(ChatMessage::getCreateTime)
.orderByAsc(ChatMessage::getId)        // 不能省
```

`create_time` 是 `DATETIME`，精度只到**秒**。一轮对话连续写入 user + assistant 两条消息，
它们很可能落在同一秒：

```
id=6  user       createTime=2026-10-21T16:25:44
id=7  assistant  createTime=2026-10-21T16:25:44      ← 完全相同的秒
```

只按 `create_time` 排序时，顺序由数据库决定（不保证稳定）——
用户可能看到"回答出现在提问之前"。

**这类 bug 不报错、平时碰巧正常，压力大或换数据库版本时才暴露。**

### 4.5 分页：上限 + 最内层兜底

```java
// Controller：给用户友好提示
@Max(ConversationQueryService.MAX_PAGE_SIZE) int size

// Service：真正兜底
private int normalizeSize(int size) {
    return size < 1 ? 20 : Math.min(size, MAX_PAGE_SIZE);   // 100
}
```

**Controller 的校验只对 HTTP 请求生效**；定时任务、内部调用、单元测试直接调 Service 会绕过。
**关键约束必须放在最内层。**

上限 100 的理由：不限制的话 `size=100000` 就是一个免费的拖库接口。

### 4.6 查询用 `user_id` 而非 `LIKE 'u1:%'`

```java
.eq(Conversation::getUserId, userId)          // 推荐
.likeRight(Conversation::getId, "u1:")        // 不推荐
```

| 对比 | `eq(user_id)` | `likeRight` |
|---|---|---|
| 索引 | 命中 `idx_user_update` | 只能靠主键前缀 |
| 语义 | "这个用户的会话" | "id 以 u1: 开头的行" |
| 格式变化 | 不受影响 | 前缀规则一变立刻失效 |

**能用字段过滤就别靠字符串格式。**

### 4.7 用 `LambdaQueryWrapper` 而非字符串字段名

```java
new LambdaQueryWrapper<Conversation>().eq(Conversation::getUserId, userId)   // 字段改名 → 编译失败
new QueryWrapper<Conversation>().eq("user_id", userId)                       // 字段改名 → 运行时 500
```

**让编译器帮你查字段名。**

### 4.8 分页插件的工作原理

一次 `selectPage` 实际发出两条 SQL：

```sql
SELECT COUNT(*) FROM conversation WHERE user_id = ?
SELECT id, user_id, title, create_time, update_time
FROM conversation WHERE user_id = ? ORDER BY update_time DESC LIMIT 20 OFFSET 0
```

**`LIMIT/OFFSET` 是 `PaginationInnerInterceptor` 拦截后改写出来的**，
而 SQL 改写依赖 JSqlParser（MyBatis-Plus 3.5.9+ 需要额外引入 `mybatis-plus-jsqlparser`）。
**插件不配不会报错，只会静默返回全表数据。**

---

## 五、接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/agent/chat` | 同步对话（带多轮记忆） |
| POST | `/agent/chat/stream` | 流式对话（SSE） |
| GET | `/agent/conversations` | 我的会话列表（分页，按活跃倒序） |
| GET | `/agent/conversations/{id}/messages` | 某会话的消息（分页，按时间正序） |
| DELETE | `/agent/conversation/{id}` | 删除会话（记忆 + 归档） |

**所有涉及"某个会话"的接口都复用 `resolveConversationId` 做归属校验** ——
校验逻辑只有一份，改一次三处生效。

**消息查询接口不校验的后果比对话接口更严重**：攻击者拿到 conversationId 即可直接读库，
不需要模型参与、不需要诱导。

---

## 六、贯穿本模块的 8 条规律

| # | 规律 | 出处 |
|---|---|---|
| 1 | 实体 = 数据库形状，DTO = 接口形状，永不混用 | `Conversation` → `ConversationSummary` |
| 2 | 判断+写入必须由数据库原子完成 | `upsert` vs 先查后写 |
| 3 | 关键约束放最内层，外层只做友好提示 | `normalizeSize` + `@Max` |
| 4 | 校验规则必须与存储容量对齐 | `@Size(max=64)` vs `VARCHAR(64)`；`buildTitle` 截断到 100 |
| 5 | 排序必须保证确定性 | `(create_time, id)` 双键 |
| 6 | 能吞的异常和不能吞的异常要分清 | 归档吞、删除抛 |
| 7 | 权威信息来自服务端，不采信客户端 | 会话归属用 token 里的 userId |
| 8 | 能推导的东西不要存第二份 | 前缀不落库；`user_id` 冗余存是为了走索引（可权衡的例外） |

---

## 七、已知限制

| 限制 | 说明 | 后续 |
|---|---|---|
| **窗口按消息条数（20）而非 token 数** | 一条长消息可能顶几十条短消息，实际上下文规模不稳定 | 改为按 token 估算裁剪 |
| **流式接口不记录 token 用量** | 用的是 `.stream().content()`，只拿到文本，拿不到 `Usage` | 改用 `.stream().chatResponse()` 逐块解析 |
| **无会话重命名接口** | `title` 只取首条消息，用户无法自定义 | 加 PATCH 接口 |
| **无用量统计报表** | token 存在 `message` 表，但没有按用户/按时段的聚合查询 | 加统计接口 |
| **同会话并发无串行化** | 同一用户并发向同一会话发消息，历史写入顺序不确定 | 加会话级锁或幂等键 |
| **归档表无限增长** | 没有 TTL 或归档策略 | 按时间分区或冷热分离 |

---

## 八、面试可以这么讲

**架构（30 秒）**

> "对话记忆做了两套存储：Spring AI 的 `ChatMemory`（窗口 20 条，给模型喂上下文）和
> 自己的 `conversation` + `message`（全量归档，给用户看历史）。
> 因为窗口表会物理删除旧消息，不能当历史记录用。"

**关键取舍（每个都能被追问）**

| 追问 | 答案 |
|---|---|
| 为什么分两张表 | 窗口会删数据；且窗口表缺 `user_id`、`title`、token 列 |
| 为什么用 upsert | 先查后写在并发下会撞主键，和"注册查重挡不住并发"同理 |
| 为什么排序加 id | `DATETIME` 精度到秒，一轮对话两条消息常同秒（我实测过） |
| 为什么归档失败吞、删除失败抛 | 次要失败不压垮主功能；但"半完成的破坏性操作"比报错更糟 |
| 为什么查询用 user_id 不用 LIKE | 语义清晰、命中复合索引、前缀规则变化时不失效 |

**踩过的坑**

| 坑 | 学到什么 |
|---|---|
| `VARCHAR(36)` 装不下 `u1:` + UUID | 读官方建表脚本，别假设列宽够用 |
| `@Size(100)` vs `VARCHAR(64)` 不一致 | 校验上限必须和存储容量对齐，否则变成 500 |
| 同秒写入导致排序不稳 | 时间精度不够时用主键兜底 |
| 客户端断开后 Flux 仍在跑 | 不 `dispose` 就是白烧 token（真金白银） |
