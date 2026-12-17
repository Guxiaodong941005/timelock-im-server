# TimeLock 自研 IM Java 后台接入文档

> 适用代码：`linglong-1.0` 当前工作区。本文按实际代码审查结果编写。目标是说明现有单体后台如何无感从环信切到自研 IM，以及新的业务后台/联调环境应如何部署和调用。

---

## 1. 接入结论与边界

### 1.1 当前实现形态

现有后台不是独立的 Maven 多模块 IM SDK，而是 `pb-server` Spring Boot 单体中的 `com.pb.main.im` 业务模块。它由以下部分组成：

- WebSocket：Spring WebSocket `/server/im-ws` + 可选 Netty WebSocket `im.ws.port`
- 核心服务：`IMService` / `IMServiceImpl`
- 持久化：`ImPersistenceService`、MyBatis Mapper、MySQL 表
- 在线状态：`SessionManager` + Redis Hash + Redis Pub/Sub
- 离线推送：`ApnsPushService`
- REST 兜底：`/server/im-manage/**`
- 环信兼容层：`HXServiceSelfImpl`

因此，**当前不存在可直接给第三方 Java 后台 `implementation 'xxx:im-sdk'` 的独立后台 SDK 制品**。如果“后台接入”是指现有 `pb-server` 内部业务迁移，已经可以通过 `im.provider=self` 无感切换；如果是指另一个 Java 服务接入 IM 能力，当前只能：

1. 复用同一 `pb-server` 的 REST/WS 接口；或
2. 把 `com.pb.main.im` 抽成独立 Maven module/artifact 后依赖；或
3. 在服务内新增薄 facade，禁止外部直接依赖内部实现细节。

### 1.2 对原环信业务代码的无感程度

后台已经通过 Spring 条件 Bean 做了替换：

- `im.provider=self`：启用 `HXServiceSelfImpl`
- `im.provider=hx`：启用原 `HXServiceImpl`

原业务仍注入 `HXService`，多数调用点不用改：

```java
@Autowired
private HXService hxService;

hxService.sendMsg(fromUserId, targetUserId, content);
hxService.sendSysMsg(targetUserId, content);
hxService.userRegister(user);
```

适配层保留环信时代的账号表、好友、黑名单语义，但实际消息发送走自研 IM：

- `sendMsg` -> `IMService.sendPeerMessage`
- `sendSysMsg` -> `IMService.sendSysMsg`
- `userRegister` -> 更新 `TbHxUser` 兼容记录，不再注册环信远端账号
- 好友/黑名单 -> 落本地 MySQL 关系表，不再调用环信 REST

### 1.3 当前明确限制

1. 只实现单聊；没有群聊、聊天室、多端在线。
2. 同一 `userId` 单点登录，新连接会踢旧连接（`1005 AUTH_KICK`）。
3. 消息保留默认 7 天，不能当长期漫游。
4. Android 厂商离线推送尚未实现；服务端当前完整实现的是 APNs。
5. Spring WS 与 Netty WS 两套实现并存，长期存在行为漂移风险；生产建议明确一个主入口。
6. 会话列表当前没有返回稳定的对端已读水位 `peerReadSeq`，重装后已读回执恢复不完整。
7. 现有仓库配置文件中存在历史密钥类配置；部署文档不复述这些值。生产密钥必须改用环境变量或密钥管理系统。

---

## 2. 服务部署前置条件

- JDK 11
- Maven 3.x
- MySQL（兼容现有 MyBatis/MySQL 语法）
- Redis（登录 Token、在线状态、发号、跨节点路由都依赖）
- Spring Boot 2.1.4 单体工程正常启动
- 客户端可访问业务 HTTP 端口和 WS 端口

---

## 3. 数据库初始化

执行 `docs/sql/im.sql` 中的 IM 表结构。核心表：

### 3.1 `t_im_message`

关键约束：

- `uk_client_msg(sender_id, client_msg_id)`：客户端幂等去重
- `uk_conv_seq(conversation_id, server_seq)`：会话内序号唯一

关键字段：

- `msg_id`：服务端消息 ID
- `client_msg_id`：客户端消息 ID
- `conversation_id`：规范化单聊会话 ID
- `sender_id` / `receiver_id`
- `msg_type`、`content`、`media_url`、媒体宽高/时长、计划卡片字段
- `ext_json`：服务端规范化后的扩展 JSON
- `server_seq`、`created_at`

### 3.2 `t_im_conversation`

关键约束：

- `uk_user_conv(user_id, conversation_id)`

关键字段：

- `peer_user_id`
- `last_msg_id` / `last_msg_content` / `last_msg_time`
- `unread_count`
- `is_top`
- `read_seq`
- `cleared_before_seq`

注意：`im.sql` 同时包含建表语句和后续升级 `ALTER`。全新安装执行完整文件时不要重复执行已包含的列；老库升级只执行增量 `ALTER`。

---

## 4. 核心配置

### 4.1 开关与保留期

```properties
im.provider=self
im.message.retention-days=7
```

`im.provider` 必须显式设为 `self`；`HXServiceSelfImpl` 默认也匹配缺失配置，但显式配置更安全。

### 4.2 Netty WebSocket

```properties
im.ws.enable=true
im.ws.port=8092
im.ws.path=/server/im-ws
```

当前还存在 Spring WebSocket：

```text
ws://<业务域名或IP>:<server.port>/server/im-ws
```

Android 默认从 `baseUrl` 推导的是业务端口上的 Spring WS 路径；如果生产决定使用 Netty，需要客户端配置 `customWsUrl` 指向：

```text
ws://<host>:8092/server/im-ws
```

生产建议：

- 灰度期可以双入口并存，但必须用同一协议脚本同时验证。
- 稳定后只保留一个主入口，避免 AUTH、踢线、空闲断开、推送触发逻辑长期漂移。
- 反向代理必须开启 WebSocket Upgrade，并配置足够长的 idle timeout。

### 4.3 APNs

`application.yml` 使用环境变量注入，不要把证书和私钥提交到仓库：

```bash
APNS_ENABLE=true
APNS_P8_PATH=/secure/path/AuthKey_XXXX.p8
APNS_TEAM_ID=xxxx
APNS_KEY_ID=xxxx
APNS_BUNDLE_ID=com.example.app
APNS_PRODUCTION=false   # TestFlight/App Store/AdHoc 用 true；开发签名用 false
```

也支持 p12：

```bash
APNS_P12_PATH=/secure/path/push.p12
APNS_P12_PASSWORD=xxxx
```

`APNS_PRODUCTION` 配反会出现 `BadDeviceToken`。

### 4.4 国内 Android 厂商离线推送

服务端内置自研厂商推送路由 (`ImPushRouter`)，**不接 FCM、不依赖任何第三方聚合推送服务**。客户端 AUTH 上报 `devicePlatform` + `pushChannel` 后，离线消息按通道分发到对应厂商推送服务：

| pushChannel | 厂商 | 需要的凭证 (全部经环境变量注入) |
| --- | --- | --- |
| `huawei` | 华为 Push Kit | `IM_PUSH_HUAWEI_CLIENT_ID` / `IM_PUSH_HUAWEI_CLIENT_SECRET` (AGC 项目设置的 OAuth2.0 客户端凭据) |
| `honor` | 荣耀推送 | `IM_PUSH_HONOR_APP_ID` / `IM_PUSH_HONOR_CLIENT_ID` / `IM_PUSH_HONOR_CLIENT_SECRET` |
| `xiaomi` | 小米 MiPush | `IM_PUSH_XIAOMI_APP_SECRET` / `IM_PUSH_XIAOMI_PACKAGE_NAME` (App 包名) |
| `oppo` | OPPO PUSH | `IM_PUSH_OPPO_APP_KEY` / `IM_PUSH_OPPO_MASTER_SECRET` |
| `vivo` | vivo 推送 | `IM_PUSH_VIVO_APP_ID` / `IM_PUSH_VIVO_APP_KEY` / `IM_PUSH_VIVO_APP_SECRET` |
| `meizu` | 魅族 Flyme 推送 | `IM_PUSH_MEIZU_APP_ID` / `IM_PUSH_MEIZU_APP_SECRET` |

未配置凭证的通道在启动时降级为不可用：该通道用户的离线推送跳过并告警，不影响消息链路其余部分。

#### 4.4.1 配置示例

```bash
# 华为
IM_PUSH_HUAWEI_CLIENT_ID=103xxxxxx
IM_PUSH_HUAWEI_CLIENT_SECRET=xxxx
# 可选：自研 IM 在 AGC 申请"服务与通讯"类目后配置，未申请留空 (走营销配额，可能限频)
IM_PUSH_HUAWEI_CATEGORY=IM
# 可选：通知点击行为，默认 3 (启动应用)；1 为自定义 intent action，需同时配置：
IM_PUSH_HUAWEI_CLICK_ACTION_TYPE=3
IM_PUSH_HUAWEI_CLICK_ACTION=

# 荣耀
IM_PUSH_HONOR_APP_ID=xxxx
IM_PUSH_HONOR_CLIENT_ID=xxxx
IM_PUSH_HONOR_CLIENT_SECRET=xxxx

# 小米
IM_PUSH_XIAOMI_APP_SECRET=xxxx
IM_PUSH_XIAOMI_PACKAGE_NAME=com.example.app
# 可选：MIUI 通知渠道 (客户端需创建同名 channel)
IM_PUSH_XIAOMI_CHANNEL_ID=im_chat

# OPPO
IM_PUSH_OPPO_APP_KEY=xxxx
IM_PUSH_OPPO_MASTER_SECRET=xxxx
IM_PUSH_OPPO_CHANNEL_ID=im_chat

# vivo
IM_PUSH_VIVO_APP_ID=10004
IM_PUSH_VIVO_APP_KEY=xxxx
IM_PUSH_VIVO_APP_SECRET=xxxx
# 可选：0 运营消息 / 1 系统消息。IM 聊天应申请系统消息权限后填 1
IM_PUSH_VIVO_CLASSIFICATION=1

# 魅族
IM_PUSH_MEIZU_APP_ID=xxxx
IM_PUSH_MEIZU_APP_SECRET=xxxx
```

`application.yml` 侧对应 `im.push.<channel>.*` 配置项，使用环境变量占位，**严禁把 appSecret/masterSecret 直接写入仓库**。

#### 4.4.2 路由与降级规则

- 显式 `pushChannel` 优先；iOS 未上报通道时兜底 APNs (兼容老客户端)。
- Android 设备未上报通道或通道无法识别：**明确拒绝误发 APNs**，日志告警提示接入方。
- 厂商明确反馈 token 失效 (卸载/解订阅) 时自动摘除绑定，与 APNs 410 处理一致。
- 鉴权令牌 (华为/荣耀/OPPO/vivo) 自动缓存并按 80% 有效期提前刷新，过期/鉴权失败自动重取。
- 厂商 HTTP 推送在独立线程池异步执行，不会阻塞消息主链路；推送失败不影响落库与在线 PUSH。

#### 4.4.3 必须知道的厂商配额限制

各家对"运营/营销类"通知栏消息有**每日条数限额**，IM 聊天属于高频场景：

- 华为/荣耀：应在控制台为应用申请"服务与通讯"消息类别 (自研 IM 可申请 IM 类目)
- vivo：申请"系统消息"权限并把 `IM_PUSH_VIVO_CLASSIFICATION` 设为 1
- 小米/OPPO：私信类通道需在推送平台申请，否则按公信消息限额

未完成类目申请前，离线推送可能静默限频。这是厂商平台规则，任何自研方案都绕不开。

---

## 5. WebSocket 协议

### 5.1 通用 Packet

所有消息都是 JSON 文本帧：

```json
{
  "cmd": 2001,
  "seq": "client-generated-string",
  "code": 0,
  "msg": "",
  "data": {}
}
```

约束：

- `seq` 必须是字符串。
- 请求 ACK 使用相同 `seq`，命令字通常为 `cmd + 1`。
- 服务端主动 PUSH 的 `seq` 固定为 `"0"`。
- 顶层必须有 `code/msg`，客户端不能只看 `data`。

### 5.2 命令字

| 命令 | 含义 | 方向 |
| --- | --- | --- |
| 1001 | AUTH | client -> server |
| 1002 | AUTH_ACK | server -> client |
| 1003 | HEARTBEAT | client -> server |
| 1004 | HEARTBEAT_ACK | server -> client |
| 1005 | AUTH_KICK | server -> client |
| 2001 | MSG_SEND | client -> server |
| 2002 | MSG_SEND_ACK | server -> client |
| 2003 | MSG_PUSH | server -> client |
| 2004 | MSG_PUSH_ACK | client -> server |
| 2005 | MSG_READ | client -> server |
| 2006 | MSG_READ_ACK | server -> client |
| 2007 | MSG_REVOKE | client -> server |
| 2008 | MSG_REVOKE_ACK | server -> client |
| 2009 | MSG_READ_NOTIFY | server -> 消息发送方 |
| 3001 | SYNC_PULL | client -> server |
| 3002 | SYNC_PULL_ACK | server -> client |

### 5.3 AUTH

```json
{
  "cmd": 1001,
  "seq": "auth-1",
  "code": 0,
  "msg": "",
  "data": {
    "userId": "10086",
    "token": "业务JWT",
    "deviceToken": "可选推送设备Token",
    "devicePlatform": "可选: ios / android",
    "pushChannel": "可选: apns / huawei / xiaomi / oppo / vivo / honor / meizu"
  }
}
```

鉴权逻辑：

1. 校验 JWT 签名。
2. 校验 JWT 内用户 ID 与传入 `userId` 一致。
3. 校验 Redis 中当前登录 Token 与传入 token 完全一致。

成功后连接绑定用户。相同用户再次登录时旧连接收到 `1005 AUTH_KICK` 并被关闭。

推送绑定规则：

- `deviceToken` 与 `devicePlatform`/`pushChannel` 一起存入 Redis 在线会话，保留期与登录态一致。
- Android 客户端必须同时上报 `devicePlatform=android` 和有效 `pushChannel`，否则离线推送无法路由 (服务端拒绝把 Android token 误发 APNs)。
- 重复 AUTH 可用于刷新 token 绑定 (如厂商 token 轮换)；不带 token 的 AUTH 会清除旧绑定。
- 登出或厂商/APNs 反馈 token 失效时绑定被摘除，该设备不再收到此账号的离线推送。

### 5.4 发送单聊消息

```json
{
  "cmd": 2001,
  "seq": "send-001",
  "code": 0,
  "msg": "",
  "data": {
    "clientMsgId": "uuid-without-dash",
    "receiverId": "20001",
    "msgType": 1,
    "content": "hello",
    "timestamp": 1760000000000
  }
}
```

成功 ACK：

```json
{
  "cmd": 2002,
  "seq": "send-001",
  "code": 0,
  "msg": "success",
  "data": {
    "clientMsgId": "uuid-without-dash",
    "msgId": "服务端消息ID",
    "serverSeq": 12,
    "timestamp": 1760000000100
  }
}
```

接收方收到 `2003 MSG_PUSH` 后应立即回：

```json
{
  "cmd": 2004,
  "seq": "0",
  "code": 0,
  "msg": "",
  "data": { "msgId": "服务端消息ID" }
}
```

`2004` 只表示接收设备已经收到推送，用于取消 APNs 补推；它不是“对方已读”。已读必须走 `2005/2006/2009`。

### 5.5 消息类型

| msgType | 类型 | 必填约束 |
| --- | --- | --- |
| 1 | 文本 | `content` 非空，最长 5000 字符 |
| 2 | 图片 | `mediaUrl` 或 `content` 可作为媒体地址；服务端可补全七牛 key |
| 3 | 语音 | `mediaUrl` 必填，`mediaDuration > 0` |
| 4 | 视频 | `mediaUrl` 必须是 http/https，`mediaDuration` 1~600 秒 |
| 5 | 计划卡片 | `planId` 必填 |
| 6 | 系统消息 | 仅服务端 SYSTEM 身份可发 |
| 7 | 撤回占位 | 客户端不能通过发送接口创建 |

### 5.6 幂等和错误码

- 同一个 `(senderId, clientMsgId)` 已落库：直接返回原消息的 `2002` 成功 ACK。
- 同一个 `clientMsgId` 正在并发处理：返回 `code=409`，客户端应带同一 `clientMsgId` 稍后重试。
- 参数错误：`400`
- 未鉴权：`401`
- 黑名单/伪造系统消息等：`403`
- 接收方不存在：`404`
- 持久化失败：`500`

客户端重试时不能更换 `clientMsgId`，否则会失去幂等保护。

### 5.7 已读

```json
{
  "cmd": 2005,
  "seq": "read-001",
  "code": 0,
  "msg": "",
  "data": {
    "peerUserId": "20001",
    "readSeq": 12
  }
}
```

规则：

- `readSeq` 必须大于 0。
- 服务端会把过大值 clamp 到该会话中“接收方为当前用户”的最大 `serverSeq`。
- `2006` 只是上报者 ACK。
- 只有消息发送方收到 `2009 MSG_READ_NOTIFY` 才能更新“对方已读”。

### 5.8 撤回

```json
{
  "cmd": 2007,
  "seq": "revoke-001",
  "code": 0,
  "msg": "",
  "data": { "msgId": "服务端消息ID" }
}
```

限制：只能撤回自己发送的消息，时间窗 2 分钟。撤回成功后消息类型置为 7，摘要为 `[消息已撤回]`，对端在线时收到 `2003 MSG_PUSH`，离线时依赖同步拉取。

### 5.9 同步拉取

```json
{
  "cmd": 3001,
  "seq": "sync-001",
  "code": 0,
  "msg": "",
  "data": {
    "conversationId": "可选",
    "peerUserId": "可选",
    "lastSeq": 0,
    "beforeSeq": 0,
    "beforeTime": 0,
    "limit": 20
  }
}
```

- 指定 `peerUserId` 或 `conversationId`：单会话拉取。
- 两者都为空：Inbox 模式，返回当前用户发送/接收的近期消息。
- `lastSeq`：增量向后拉取。
- `beforeSeq` / `beforeTime`：历史向前翻页。
- 服务端会过滤 `cleared_before_seq` 之前的历史和超过保留期的数据。

### 5.10 会话 ID 与 ext

- 服务端规范化会话 ID：两个 userId 字符串升序拼接为 `small_big`。
- 客户端本地可以用 `peerUserId` 做 UI key，但发送到服务端时必须能解析为规范会话。
- `ext` 必须是 JSON 对象；服务端会剔除 `local_` 前缀 key。
- `ext` 序列化后最大 16 KiB。
- `reply_msg_id` 可由客户端传入，但 `reply_text/reply_sender_id/reply_available` 由服务端按同会话原消息重新生成，客户端伪造字段不会采信。

---

## 6. REST 接口

REST 统一需要现有业务登录头：

```http
token: <业务JWT>
sysVersion: <iOS/通用客户端版本>
```

Android 老链路也可以使用 `androidVersion` 替代 `sysVersion`；服务端 `AuthInterceptor` 只要求二者至少一个存在且版本不低于服务端锁定版本。Android SDK 当前会同时附带的 `platform` Header 不参与该鉴权判断。

普通 REST 返回值由全局 `ResponseAdvice` 统一包装，成功业务码为 `10000`。多数 `data` 会使用后端配置的 AES 规则加密；客户端需要与 Android `TLIMRestClient` 一样兼容明文对象、明文数组和加密字符串三种形式。

基路径：`/server/im-manage`

| 方法/路径 | 说明 |
| --- | --- |
| `GET /conversations` | 当前用户会话列表 |
| `POST /sync-pull` | 增量/离线同步，支持 `hasMore/maxSeq` |
| `POST /history` | 历史兼容接口，仅返回消息数组 |
| `POST /pin` | 置顶；query 参数 `peerUserId` 或 `conversationId`，`isPinned` |
| `POST /delete-conversation` | 删除会话行；query 参数 `peerUserId` 或 `conversationId` |
| `DELETE /conversation/{conversationId}` | RESTful 删除会话 |
| `POST /clear-history` | 服务端清空墓碑；body `peerUserId` 或 `conversationId` |
| `POST /read` | 标记已读；body `peerUserId/conversationId/readSeq` |
| `POST /send` | REST 兜底发送消息 |
| `POST /revoke` | 撤回消息 |

联调时不要只依赖 REST。正式实时链路必须验证 WebSocket ACK 和 PUSH。

### 6.1 媒体上传接口

这些接口不属于 `/server/im-manage`，但 Android SDK 发送图片/语音时依赖：

| 方法/路径 | multipart 字段 | 当前用途 |
| --- | --- | --- |
| `POST /server/file-manage/upload-img` | `imgFile` | Android 图片消息上传；返回完整 URL 或七牛相对 key |
| `POST /server/common/upload-audio` | `file`，可选 `duration` | Android 语音消息上传；当前客户端使用该路径 |
| `POST /server/file-manage/upload-audio` | `file`，可选 `duration` | 等价/兼容入口 |
| `POST /server/common/upload-video` | `file`，可选 `duration` | 视频上传入口 |
| `POST /server/file-manage/upload-video` | `file`，可选 `duration` | 等价/兼容入口 |

返回值仍是统一 `ResultVO`，成功码 `10000`，非白名单接口的 `data` 会按全局规则 AES 加密。发送视频消息时服务端要求最终 `mediaUrl` 必须是完整 `http/https` 地址；图片/语音的七牛相对 key 可在发送消息时由服务端按 `qiniu.domain` 补全。

### 6.2 UIKit 业务接口依赖

Android UIKit 默认 Provider 还依赖以下既有业务接口，后台部署时必须保留：

```text
POST /server/friend-manage/friend-page
POST /server/friend-manage/friend-check
POST /server/friend-manage/friend-apply
POST /server/friend-manage/move-friend
POST /server/black-user-manage/black-user
POST /server/plan-manage/planInfo
```

这些接口决定好友关系、陌生人分组、加好友、删除好友、拉黑和计划卡片打开行为。若新后台不提供这些接口，宿主必须替换 `TLIMUIKit.friendProvider` / `planCardProvider`。

---

## 7. 业务后台迁移指南

### 7.1 已有 pb-server 内部业务

推荐保持 `HXService` 调用不变，切换配置即可：

```properties
im.provider=self
```

上线前检查所有调用点：

```bash
grep -R "sendSysMsg\|sendMsg\|userRegister\|addFriend\|moveFriend\|doBlack" src/main/java
```

重点关注返回值。原环信 REST 某些失败可能只写日志；自研实现会把黑名单、用户不存在、参数错误映射为失败并返回 `false` 或抛出业务异常。调用方不能忽略 `false`。

### 7.2 新 Java 业务服务

当前不建议直接复制 `com.pb.main.im` 到新服务，因为它依赖：

- 现有用户表/好友表/黑名单表
- 当前登录 Token 的 Redis 结构
- 当前敏感词 Redis key
- 当前 `ResultVO`/鉴权拦截器/AES 规则
- 当前 MySQL schema

正确接入顺序：

1. 如果只是向用户发系统消息，优先由 `pb-server` 暴露一个受控内部 RPC/REST facade。
2. 如果要完整托管 IM，先把 `com.pb.main.im` 抽象成独立 Maven module，显式定义用户、好友、黑名单、TokenVerifier、PushProvider 等 SPI。
3. 发布版本化 artifact 后再让其他后台依赖，不要依赖包名级内部实现。

### 7.3 环信回滚

保留 `im.provider=hx` 可回滚到原 `HXServiceImpl`。但注意：

- 自研 IM 期间产生的消息不会自动同步回环信。
- 客户端协议已经从环信 SDK 改为自研 WS；仅切回后台 REST 适配层不能让新版客户端重新使用环信实时通道。
- 回滚只适合旧版本客户端/应急窗口，不是完整双写迁移方案。

---

## 8. Redis 键与运维语义

核心键：

```text
im:user:session:<userId>          在线状态 Hash
im:device:token:<deviceToken>     设备 token 反查 userId
im:conv:<conversationId>:seq      会话发号器
im:msg:dedup:<senderId>:<clientMsgId>  消息幂等锁/DONE 标记
im:push:pending:<receiverId>:<msgId>   PUSH 送达确认窗口
```

在线判断不是只看 `online=1`，还要求 `activeAt` 在 90 秒窗口内。心跳只续 `activeAt`，不会把离线用户重新置在线。

跨节点能力依赖 Redis Pub/Sub；如果多实例部署，所有实例必须连接同一 Redis 逻辑库，否则会出现“在线但路由不到”的问题。

---

## 9. 联调与验收 Checklist

### 9.1 基础链路

- [ ] 两个用户可以完成 `1001/1002` AUTH。
- [ ] `1003/1004` 心跳 ACK 的 `seq` 与请求完全一致。
- [ ] `2001` 发送后发送者收到 `2002`，接收者收到 `2003`。
- [ ] 接收者 `2004` 能取消 5 秒 APNs 补推。
- [ ] 相同 `clientMsgId` 重试不会产生第二条消息。
- [ ] 断网重连后 `3001/3002` 能补拉缺失消息。

### 9.2 会话语义

- [ ] 已读只在 `2009` 后更新对端 UI。
- [ ] 2 分钟内可撤回，超过时间拒绝。
- [ ] 清空历史后重登不会恢复清空点之前消息。
- [ ] 删除会话后新消息能重建会话。
- [ ] 置顶状态重启 App 后与服务端一致。

### 9.3 运维

- [ ] Spring WS 与 Netty WS 二选一作为生产主入口。
- [ ] Nginx/LB WebSocket Upgrade 与 idle timeout 配置正确。
- [ ] APNs 环境与安装包签名环境一致。
- [ ] 多实例共用同一 Redis。
- [ ] 7 天清理任务不会造成发号回退。

---

## 10. Demo / 测试脚本

`docs/test_im_client.py` 和 `docs/ios_ws_simulator.py` 是协议联调脚本，不是 Java SDK Demo。它们依赖 `/tmp/test_tokens.json` 或 `/tmp/ios_test_tokens.json` 中的测试用户和 token，可验证：

- Spring WS 与 Netty WS 双入口
- AUTH、心跳、发送、PUSH、PUSH_ACK
- REST 会话列表
- iOS 客户端协议形状

Java 工程已有 IM 单元测试文件，但本机审查时环境没有 `mvn` 命令，未能实际执行；接入前应先在 CI/开发机执行：

```bash
mvn test
```

---

## 11. 建议优先补齐的差距

1. **服务端会话列表补 `peerReadSeq`**：查询对端会话行的 `read_seq` 后返回，解决重装/跨设备已读恢复。
2. **明确唯一 WS 入口**：Spring WS 或 Netty 二选一，另一套只保留灰度/兼容并持续跑协议一致性测试。
3. **抽象独立 Java facade/SDK**：对外只暴露 `sendSysMsg`、`sendPeerMessage`、会话管理、Webhook/回调，不暴露内部表结构。
4. **Android 推送通道**：服务端设备 token 需要区分 iOS/Android 和厂商通道。
5. **密钥治理**：仓库中的历史密钥类配置应迁移到环境变量/密钥管理，并轮换已暴露凭据。
6. **用户资料 VIP 精确类型**：后端资料接口补充明确 `vipType`，避免客户端用 `vipDays` 猜测。
