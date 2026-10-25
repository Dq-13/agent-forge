# agent-forge

AI 智能体平台（开发中）

一个基于 Spring Boot 3 的智能体平台，目标是把「工具注册与编排」「多轮对话记忆」
「流式输出」这些 Agent 能力做成可复用的基础设施。

> 当前进度：
> - ✅ **第 1 步（用户体系 + 认证）已完成**
> - ✅ **第 2 步（接入大模型 + 单轮/流式对话）已完成**
> - 🚧 **第 4 步（多轮对话记忆）基本完成**（MySQL 持久化 + 会话隔离 + 归档 + 会话列表/消息查询；上下文按 token 裁剪待做）
> - ⬜ 第 3 步（工具注册与编排）未开始 —— 这是本项目与"套壳聊天"的核心差异

## 文档

| 文档 | 内容 |
|---|---|
| [对话记忆模块说明](docs/memory-module.md) | 两张表的分工、类职责、关键取舍、已知限制与面试话术 |

## 技术栈

| 层 | 选型 | 版本 |
|---|---|---|
| 框架 | Spring Boot | 3.5.15 |
| 语言 | Java | 17 |
| 持久层 | MyBatis-Plus | 3.5.17 |
| 数据库 | MySQL | 8.0 |
| 缓存 | Redis | 8.x |
| 安全 | Spring Security + JJWT | 6.5 / 0.12.5 |
| **大模型** | **Spring AI + DeepSeek** | **1.1.8 / deepseek-chat** |
| 接口文档 | springdoc-openapi | 2.9.1 |

> ⚠️ 版本联动关系：Spring AI 1.1.8 的 starter 硬依赖 Spring Boot 3.5.15，
> 所以 Boot 不能停留在 3.2.x。MyBatis-Plus 3.5.17 与 springdoc 2.9.1 同样面向 Boot 3.5.x。

## 快速开始

### 前置条件

- JDK 17
- MySQL 8.0+
- Redis（本地 6379）
- DeepSeek API Key（[platform.deepseek.com](https://platform.deepseek.com) 申请）

### 1. 建库建表

用 root 执行建表脚本（含最小权限账号的创建）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < docs/setup/init_agentforge.sql
```

再创建对话记忆表（Spring AI 的 ChatMemory 存储表）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < docs/setup/chat_memory_table.sql
```

> 💡 为什么这两张表要手动建、而不是让应用自动建：
> 应用连接用的账号 `agentforge_app` **只有 DML 权限，没有 DDL 权限**（最小权限原则）。
> 建表是运维动作，应用只负责读写数据。

### 2. 配置本地凭据

在项目根目录创建 `.env`（**该文件已在 `.gitignore` 中，不会提交**）：

```properties
# 数据库账号密码（对应 docs/setup/init_agentforge.sql 里创建的 agentforge_app）
DB_PASSWORD=请填入你的数据库密码

# JWT 签名密钥（至少 32 字节；64 个十六进制字符会被 JJWT 推断为 HS512）
JWT_SECRET=请填入你自己生成的密钥

# DeepSeek 大模型 API Key
DEEPSEEK_API_KEY=sk-请填入你自己的key
```

**JWT 密钥生成方式**（PowerShell）：

```powershell
-join ((1..32) | ForEach-Object { '{0:x2}' -f (Get-Random -Max 256) })
```

`application.yaml` 通过 `spring.config.import` 自动加载这个文件：

```yaml
spring:
  config:
    import: optional:file:.env[.properties]
```

> ⚠️ **三项都不给默认值**。未配置时启动会直接报 `Could not resolve placeholder 'xxx'`，
> 让配置问题在第一秒暴露，而不是静默地用错误凭据跑下去。

### 3. 启动

```bash
./mvnw spring-boot:run
```

访问接口文档：http://localhost:8081/swagger-ui.html

## 接口清单

### 认证（第 1 步）

| 方法 | 路径 | 说明 | 需要登录 |
|---|---|---|---|
| POST | `/auth/register` | 注册 | 否 |
| POST | `/auth/login` | 登录，返回 JWT | 否 |
| GET | `/auth/me` | 查询当前登录用户 | **是** |
| POST | `/auth/logout` | 登出（token 加入黑名单） | **是** |

### 智能体（第 2 / 4 步）

| 方法 | 路径 | 说明 | 需要登录 |
|---|---|---|---|
| POST | `/agent/chat` | 对话（带多轮记忆，同步返回） | **是** |
| POST | `/agent/chat/stream` | 对话（SSE 流式，逐字推送） | **是** |
| GET | `/agent/conversations` | 我的会话列表（分页，按最后活跃倒序） | **是** |
| GET | `/agent/conversations/{conversationId}/messages` | 某会话的消息列表（分页，按时间正序） | **是** |
| DELETE | `/agent/conversation/{conversationId}` | 删除会话（记忆 + 归档一起清） | **是** |

#### 同步对话

```json
{ "message": "我叫王小明，请记住这个名字" }
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "conversationId": "u1:196705627f634d70951acbd7aa67a0f0",
    "answer": "好的，王小明，我记住了。"
  }
}
```

**第二轮**：把上一轮返回的 `conversationId` 原样带上，模型就能看到之前的上下文。

```json
{ "message": "我叫什么名字？", "conversationId": "u1:196705627f634d70951acbd7aa67a0f0" }
```

```json
{ "code": 200, "data": { "conversationId": "u1:196705627f634d70951acbd7aa67a0f0", "answer": "你叫王小明。" } }
```

#### 流式对话（SSE）

```
POST /agent/chat/stream
Accept: text/event-stream
Body: { "message": "用三句话介绍你自己", "conversationId": "u1:..." }   // conversationId 可省略
```

响应是一串 SSE 事件，**逐字推送**：

```
event:meta
data:u1:3f2a9c1e5b7d4a8f9c0e1d2b3a4f5e6d       ← 第一个事件：会话 id

event:message
data:"你好"

event:message
data:"！"

event:message
data:"我是"                                    ← 持续到达，前端追加渲染
```

> ⚠️ **`data` 是 JSON 字符串（带引号）**，不是纯文本。
> 因为 SSE 的帧格式是一行一个 `data:` 字段，而模型输出里常有换行（markdown 列表、代码块），
> 直接发原文会把一个事件拆成多行、破坏帧结构。JSON 序列化后换行变成字面的 `\n`，始终安全。
> 前端用 `JSON.parse(event.data)` 取回原文。

用 curl 测试时必须加 `-N`（禁用缓冲），否则看不到逐字效果：

```bash
curl -N -X POST http://localhost:8081/agent/chat/stream \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream" \
  -H "Authorization: Bearer <token>" \
  -d '{"message":"用三句话介绍你自己"}'
```

**清理会话**：

```bash
curl -X DELETE http://localhost:8081/agent/conversation/u1:3f2a... \
  -H "Authorization: Bearer <token>"
```

## 架构说明

```
controller/    接口层：参数校验、组装响应、会话归属校验
service/       业务层：查重、加密、密码比对
mapper/        数据层：MyBatis-Plus
entity/        实体：与数据库表一一对应
dto/           请求/响应对象（不直接把实体返给前端）
filter/        JWT 认证过滤器
security/      LoginUser（放入 SecurityContext 的 principal）
config/        Security / Redis / MyBatis-Plus / Spring AI 配置
common/        统一返回体、业务异常、全局异常处理
constant/      白名单等常量
utils/         JWT 工具类
```

### 认证流程

```
登录 → 签发 JWT（HS512）
     → 前端存 token，后续请求带 Authorization: Bearer <token>
     → JwtAuthenticationFilter 验签 → 写入 SecurityContext
     → AuthorizationFilter 读取身份 + SecurityConfig 的规则 → 放行 / 401 / 403
```

### 对话流程

```
POST /agent/chat  { message, conversationId? }
     ↓
① JwtAuthenticationFilter 验签 → LoginUser 放入 SecurityContext
     ↓
② AgentController
     ├─ 取当前用户 userId
     ├─ resolveConversationId()：
     │    没传 conversationId  → 生成 u{userId}:{uuid}（新会话）
     │    传了且前缀是自己的   → 沿用（多轮对话）
     │    传了但前缀不是自己的 → 403（防越权读别人的会话）
     ↓
③ ChatClient（已挂载 MessageChatMemoryAdvisor）
     ├─ 从 MySQL 的 SPRING_AI_CHAT_MEMORY 表读出该会话历史
     ├─ 把历史拼进 messages 数组（system → 历史 → 本次 user）
     ├─ 调 DeepSeek
     └─ 把本次 user 消息 + 模型回答写回表
     ↓
④ 返回 { conversationId, answer }
```

## 关键设计

### 认证与安全

- **无状态认证**：JWT 放在 `Authorization` 头，服务端不存 Session，天然支持水平扩展
- **登出用 Redis 黑名单**：JWT 无法主动失效，登出时把 token 写入 Redis，
  TTL 设为 **token 剩余有效期**，到期自动清理
- **防用户名枚举**：登录失败时「用户不存在」和「密码错误」返回完全相同的提示与错误码
- **防提权**：角色由后端写死为 `user`，且数据库有 `CHECK` 约束兜底
- **异常分层**：客户端错误全部显式映射为 4xx，只有未预期异常才 500
  —— 保证监控里的 5xx 数量等于真实的服务端故障数
- **最小权限账号**：应用连接用的数据库账号只有 DML 权限，无 DDL 权限

### 对话记忆

- **记忆存 MySQL 而非内存**：应用重启后会话历史不丢，多实例部署也能共享
- **会话按用户隔离**：`conversationId` 强制带 `u{userId}:` 前缀，服务端校验前缀，
  防止用户伪造他人的会话 id 读取别人的对话内容（越权）
- **记忆与对话历史的区别**：`ChatMemory` 只保留"当前上下文需要的"消息
  （默认 `MessageWindowChatMemory` 保留最近 20 条），
  它不是完整对话存档。完整历史需要另外建表

### 依赖外部服务

- **大模型调用失败映射为 503 而非 500**：DeepSeek 不可用属于外部依赖故障，
  不是本系统的 bug，不应污染 5xx 服务端故障监控。完整堆栈仍写入日志

## 安全说明

- 所有敏感配置（数据库密码、JWT 密钥、DeepSeek API Key）通过 `.env` 注入，
  **仓库内不含任何真实凭据**
- 密码用 BCrypt 加密存储（每次加密结果不同，内含随机盐）
- Redis 黑名单 key 的 TTL 与 token 剩余有效期对齐，不会无限堆积
- `.gitignore` 已排除 `.env`、`logs/`、`*.log`、`.idea/`、`target/`

## 已知限制

### 认证相关

- **登录接口暂无限流**，可被暴力破解（计划：Redis 计数 + 失败锁定）
- **修改密码后旧 token 仍有效**，直到自然过期（计划：token 版本号机制）
- **无 refresh token**，access token 有效期 2 小时，攻击窗口偏长
- **密钥无法轮换**（计划：`kid` 声明 + 多密钥映射）
- 权限模型暂只有 `user` / `admin` 两种角色
- 逻辑删除后用户名不可复用（用户名仍被唯一索引占用）

### 对话相关

- **上下文窗口是"最近 20 条消息"**（约 10 轮，见 `AiConfig.MEMORY_MAX_MESSAGES`），
  更早的内容会被静默丢弃。没有做摘要压缩或关键信息提取 ——
  用户问"10 轮之前说过什么"时模型答不出来
- **窗口按消息条数而非 token 数计算**：一条长消息可能顶几十条短消息，
  所以"20 条"对应的真实输入规模是不稳定的
- **token 用量只打日志，没有落库**：可以看到单次消耗，但无法做按用户/按时段的成本统计
- **没有会话列表接口**，前端无法展示"我的历史会话"（只有按 id 删除，没有查询）
- **JDBC 记忆存储不保存工具调用消息** —— 第 3 步做工具编排时要处理这个限制
- **单条消息长度上限 4000 字符**，按字符数而非 token 数计算（中文约 1~2 token/字）
- **同一会话的并发请求没有串行化**：同一用户同时对同一个 conversationId 发两条消息，
  两条都可能读到同一份历史，写入顺序也不确定

### 工程化相关

- 单元测试只覆盖了 JWT 工具类，service / controller 层无测试
- 没有集成测试（可用 Testcontainers 起真实 MySQL / Redis）
- 没有 Docker Compose，本地依赖手工安装 MySQL / Redis
- 没有 CI（编译 + 测试 + 镜像构建）

## 后续计划

- [x] 第 2 步：接入大模型 + 单轮对话 + **流式输出（SSE）**
- [x] 第 4 步：对话记忆（MySQL 持久化 + 会话隔离 + 会话清理）
- [ ] 第 3 步：工具注册与编排机制（本项目与普通"套壳聊天"的核心差异）
- [ ] 第 4 步收尾：上下文窗口按 token 裁剪、会话列表接口、用量落库
- [ ] 登录限流（Redis 计数 + 失败锁定）
- [ ] 工程化：Docker Compose、CI、集成测试
