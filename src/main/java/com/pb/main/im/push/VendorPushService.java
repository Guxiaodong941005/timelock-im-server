package com.pb.main.im.push;

/**
 * 国内 Android 厂商通道推送发送端。实现必须满足：
 * - 凭证缺失/初始化失败时 isAvailable=false 且 sendPush 安静跳过，绝不抛出影响消息主链路
 * - 日志严禁明文打印完整 deviceToken 与任何 appSecret/accessToken
 */
public interface VendorPushService {

    /**
     * 通道 wire 名称，与 {@link PushChannel#wireName()} 一致 (如 huawei/xiaomi)
     */
    String channel();

    /**
     * 凭证配置完整、发送端可用
     */
    boolean isAvailable();

    /**
     * 同步发送一条通知栏推送。调用方 (ImPushRouter) 负责异步化。
     */
    void sendPush(VendorPushMessage message);
}
