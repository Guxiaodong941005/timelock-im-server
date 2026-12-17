package com.pb.main.im.constant;

/**
 * IM 协议命令字
 */
public class IMCommand {
    /** 1001: 鉴权请求 */
    public static final int AUTH = 1001;
    /** 1002: 鉴权响应 */
    public static final int AUTH_ACK = 1002;

    /** 1003: 心跳请求 */
    public static final int HEARTBEAT = 1003;
    /** 1004: 心跳响应 */
    public static final int HEARTBEAT_ACK = 1004;

    /** 1005: 异地登录踢下线通知 (服务端->客户端，单向无ACK) */
    public static final int AUTH_KICK = 1005;

    /** 2001: 客户端上行发送消息 */
    public static final int MSG_SEND = 2001;
    /** 2002: 服务端上行确认 */
    public static final int MSG_SEND_ACK = 2002;

    /** 2003: 服务端下发推送消息 */
    public static final int MSG_PUSH = 2003;
    /** 2004: 客户端接收确认 */
    public static final int MSG_PUSH_ACK = 2004;

    /** 2005: 已读回执 (客户端上报) */
    public static final int MSG_READ = 2005;
    /** 2006: 已读回执确认 (仅应答上报者，绝不广播给对端，也不得代表对方已读) */
    public static final int MSG_READ_ACK = 2006;
    /** 2009: 对端已读通知 (服务端推给消息发送方: conversationId/peerUserId/readerId/readSeq) */
    public static final int MSG_READ_NOTIFY = 2009;

    /** 2007: 消息撤回 */
    public static final int MSG_REVOKE = 2007;
    /** 2008: 撤回确认 */
    public static final int MSG_REVOKE_ACK = 2008;

    /** 3001: 消息同步拉取 */
    public static final int SYNC_PULL = 3001;
    /** 3002: 同步拉取响应 */
    public static final int SYNC_PULL_ACK = 3002;
}
