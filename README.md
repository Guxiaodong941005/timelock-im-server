# TimeLock IM Server Reference Implementation

这是 TimeLock 自研 IM 的 Java/Spring Boot **参考实现导出仓库**，用于帮助服务端开发者理解并接入以下能力：

- 单聊 WebSocket 协议与命令字
- JWT + Redis 登录态鉴权
- 单点登录踢线
- 消息幂等、会话内 seq 发号、事务落库
- 在线/离线消息投递
- APNs 补推与客户端送达确认
- 国内 Android 厂商离线推送给路由：华为/荣耀/小米/OPPO/vivo/魅族六家通道直连 (不接 FCM、不依赖第三方聚合推送)，含鉴权令牌缓存、失效 token 摘除、异步发送
- 已读回执、撤回、清空墓碑、7 天保留
- 原环信 `HXService` 业务调用兼容层

## 重要边界

本仓库**不是可独立编译运行的完整后台服务**，也不是已发布的 Maven SDK。它是从生产单体工程中抽出的 IM 参考实现，保留了原始包结构和核心代码，便于审查、复制和二次抽象。

要真正运行，需要接入方在自己的 Spring Boot 工程中提供以下外部依赖/SPI：

- 用户、好友、黑名单实体与 Service
- 当前业务 JWT 校验和 Redis 登录态结构
- `ResultVO`、统一响应加密、鉴权拦截器
- `StringUtil`、`SensitiveWordFilter` 等工具类
- MySQL/Redis 连接与 MyBatis-Plus 配置
- APNs 凭证与环境变量
- 国内厂商推送凭证 (`im.push.<channel>.*`) 与环境变量

如果需要 Maven 依赖式接入，建议基于本仓库继续抽象独立 `timelock-im-server-sdk` module，而不是直接复制全部内部实现。

## 仓库结构

```text
src/main/java/com/pb/main/im/          IM 核心参考实现
src/main/java/com/pb/main/api/service/  环信兼容接口与自研适配层
src/main/resources/mapper/im/           MyBatis Mapper XML
src/test/java/com/pb/main/im/           核心单元测试参考
src/test/java/com/pb/main/api/          环信兼容层测试参考
docs/sql/im.sql                         MySQL DDL
docs/IM_IOS_PROTOCOL.md                 客户端协议契约
docs/IM_BACKEND_INTEGRATION.md          后台接入文档
docs/test_im_client.py                  WebSocket/REST 联调脚本
docs/ios_ws_simulator.py                iOS 协议模拟脚本
```

## 推荐阅读顺序

1. `docs/IM_BACKEND_INTEGRATION.md`：部署、协议、REST、Redis key、迁移和验收 checklist
2. `docs/IM_IOS_PROTOCOL.md`：WebSocket packet、幂等、已读、撤回、ext 约束
3. `src/main/java/com/pb/main/im/service/impl/IMServiceImpl.java`：核心业务链路
4. `src/main/java/com/pb/main/im/service/impl/ImPersistenceServiceImpl.java`：事务落库和幂等防线
5. `src/main/java/com/pb/main/im/session/SessionManager.java`：在线状态、单点登录、跨节点路由
6. `src/main/java/com/pb/main/api/service/impl/HXServiceSelfImpl.java`：原环信业务调用如何无感迁移

## 安全说明

- 本仓库不包含真实配置文件、支付密钥、Redis 密码、七牛密钥、环信密钥或 APNs 私钥。
- `CHANGE_ME_COMPAT_PASSWORD` 是占位符；真实兼容密码必须来自私有配置，且不应再承担真实鉴权。
- APNs 凭证必须通过环境变量或密钥管理系统注入，禁止提交 `.p8/.p12` 文件。
- 仓库中的联调脚本需要测试环境临时 Token；不要把真实用户 Token 写入脚本或仓库。

## License

尚未指定开源 License。默认保留所有权利；若需要第三方自由接入/二次开发，请仓库所有者显式添加 License。
