# iOS 客户端已实现的 IM 协议（Java 必须对齐）

## WebSocket
- Path: `{httpBase}/server/im-ws`  （http→ws, https→wss）
- 文本帧 JSON

## Packet
```json
{ "cmd": 1001, "seq": "client-request-id-string", "code": 0, "msg": "", "data": {} }
```
- `seq` 是 **字符串**（客户端请求唯一 ID），不要用 number。
- `code`/`msg` 在包顶层，不要只放在 data 里。

## cmd
- 1001 AUTH / 1002 AUTH_ACK
- 1003 HEARTBEAT / 1004 HEARTBEAT_ACK
- 2001 MSG_SEND / 2002 MSG_SEND_ACK
- 2003 MSG_PUSH / 2004 MSG_PUSH_ACK
- 2005 MSG_READ / 2006 MSG_READ_ACK
- 2007 MSG_REVOKE / 2008 MSG_REVOKE_ACK
- 2009 MSG_READ_NOTIFY
- 3001 SYNC_PULL / 3002 SYNC_PULL_ACK

## AUTH data
`{ "userId", "token", "deviceToken?" }`

## AUTH_ACK data
成功时 `code=0`，`data` 包含 `userId` 和 `apnsEnvironment`。鉴权失败时服务端返回 `1004` 并断开。

- `sandbox` 用于开发签名的 Xcode Debug 包，`production` 用于发行签名的包。
- `unavailable` 表示服务端未初始化 APNs 或尚未确认本次 AUTH 的设备令牌绑定。注册晚于鉴权时，客户端可用同一账号补发带令牌的 AUTH。
- 这个字段仅表示服务端环境和绑定状态。真机是否展示还取决于通知权限、签名、凭证和 Apple 的投递结果。

## MSG_SEND data（iOS 上行）
`clientMsgId, receiverId, msgType, content, mediaUrl, mediaDuration, mediaWidth, mediaHeight, planId, planTitle, planType, planStatusDesc, senderName, senderAvatar, ext?`

msgType: 1文本 2图片 3语音 4视频 5锁计划卡片 6系统 7撤回

### ext 规范（2001 上行 / 2003 PUSH / 3002 / history 全链路一致）
- ext 必须是 **JSON 对象**；数组/字符串/数字一律按空处理，不报错。
- 任何以 `local_` 开头的 key 只允许存在于客户端本地 SQLite，服务端入库前一律剔除。
- 序列化后总长超过 16 KiB 返回 400。
- 引用消息：上行只携带 `reply_msg_id`，`reply_text` / `reply_user` / `reply_sender_id` 是**不可信任输入**，会被服务端丢弃并重签：
  - 找到同会话原消息：`reply_available=true`、`reply_text`=服务端受限快照(≤200字)、`reply_sender_id`=原消息 sender。
  - 跨会话/不存在：仅保留 `reply_msg_id` 加 `reply_available=false`，不保留客户端伪造内容。
- 视频封面统一放 `ext.thumbnail_url`，必须是 http/https（非法值直接丢弃，不阻断发送）。

### 视频 (msgType=4) 校验
- `mediaUrl` 必填且必须是 http/https；`content` 仅作 `[视频]` 摘要，不能顶替 mediaUrl。
- `mediaDuration` 必填且 1~600 秒；`mediaWidth/mediaHeight` 若提供均须 > 0。

## MSG_SEND_ACK data
`{ "clientMsgId", "msgId", "serverSeq", "timestamp" }`

### 幂等语义 (2001)
- 同一 `(senderId, clientMsgId)`：已落库直接返回原 ACK；正在处理中返回 `code=409`（客户端稍后重试）；错误一律不会造成重复落库/重复 PUSH/重复未读数。

## MSG_PUSH data
完整消息：msgId, clientMsgId, conversationId, senderId, receiverId, msgType, content, media*, plan*, ext?, serverSeq, timestamp(ms)

## MSG_PUSH_ACK data

客户端成功落库或确认消息已在本地删除后，用相同 `seq` 回复 `2004`，内容为 `{"msgId":"服务端消息 ID"}`。接收者身份取自已鉴权的连接。

接收方离线时立即走 APNs。在线且已配置 APNs 时，服务端在投递前向 Redis 写入 30 秒有效的待确认标记。已确认消息取消补推。5 秒后仍未确认时，发送节点重新检查未读状态和设备令牌，消息已撤回、已读、已清空或令牌变更时跳过。超时任务由发送节点调度，节点重启时仍依赖下次增量同步补收。

## 已读回执语义 (2005/2006/2009)
- **2005 MSG_READ**（客户端上行）：`{ "peerUserId", "readSeq" }`，`readSeq` 必须 > 0；服务端可 clamp 到该会话中「接收方为当前用户」的最大 seq。readSeq<=0 或伪造会话返回失败 ACK。
- **2006 MSG_READ_ACK**（仅回上报者本连接，不代表对方已读）：`{ "conversationId", "peerUserId", "readerId", "readSeq" }`。
- **2009 MSG_READ_NOTIFY**（服务端推给消息发送方）：
```json
{
  "cmd": 2009,
  "data": {
    "conversationId": "规范化 min_max",
    "peerUserId": "阅读者ID(接收该通知的客户端应使用的本地对端键)",
    "readerId": "实际阅读者ID(由服务端鉴权会话填写)",
    "readSeq": 123
  }
}
```
客户端只有收到 2009 才可将「自己发出」的消息标记为对端已读；2006 不得更新对端已读状态。

## REST 会话管理参数
- `POST /server/im-manage/pin`：`peerUserId`(首选) 或 `conversationId`(兼容，会校验归属)；两者同传必须一致，否则 400。
- `POST /server/im-manage/delete-conversation`：同上。
- `POST /server/im-manage/clear-history`：`{ "peerUserId" }` 或 `{ "conversationId" }`，响应 `{ conversationId, peerUserId, clearedBeforeSeq }`。
  -服务端只推进当前用户自己的 `cleared_before_seq` 墓碑；history/syncPull/Inbox 三类拉取统一丢弃 `server_seq <= clearedBeforeSeq` 的消息；不影响对端。

## conversationId
单聊：两个 userId 按字符串升序拼接 `small_big`

iOS 本地会话列表用对方 userId 作为 conversationId 展示；服务端存储可用标准化 convId，REST 返回时带 peerUserId。

## REST（需要提供，iOS 后续会接）
- GET 会话列表
- GET 历史消息（按 conversationId + beforeSeq/timestamp + limit）
- POST 已读
- 媒体上传沿用现有接口

## 约束
- 不要新建独立 Maven 多模块仓库。在现有 `linglong-1.0` Spring Boot 单体里加 IM。
- MySQL / Redis 使用现有 `application-*.yml` 里的阿里云 RDS / 阿里云 Redis。禁止在本机安装 MySQL/Redis。
- 建表 DDL 用 SQL 文件放到 `docs/sql/`，可用现有库执行；不要改数据库账号密码。
- 替换环信：注册/登录不再调 HX REST；系统消息（原 HXService.sendMsg/sendSysMsg）改走自研 IM 推送。好友/拉黑继续用业务库，不要依赖环信好友关系。
- APNs：没有 p8 证书就做成可配置开关，缺证书只打日志不抛死。
- 不要 git commit / push。
