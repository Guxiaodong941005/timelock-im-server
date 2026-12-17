package com.pb.main.im.push;

import com.pb.main.util.StringUtil;

/**
 * 用户设备的离线推送绑定快照 (Redis session hash 中 deviceToken/devicePlatform/pushChannel 的只读视图)
 */
public class DevicePushBinding {

    private final String deviceToken;
    private final String devicePlatform;
    private final String pushChannel;

    public DevicePushBinding(String deviceToken, String devicePlatform, String pushChannel) {
        this.deviceToken = deviceToken;
        this.devicePlatform = devicePlatform;
        this.pushChannel = pushChannel;
    }

    public String getDeviceToken() {
        return deviceToken;
    }

    public String getDevicePlatform() {
        return devicePlatform;
    }

    public String getPushChannel() {
        return pushChannel;
    }

    public boolean hasToken() {
        return StringUtil.isNotEmpty(deviceToken);
    }

    /**
     * 解析显式上报的通道；未上报或无法识别时返回 null
     */
    public PushChannel explicitChannel() {
        return PushChannel.fromChannelName(pushChannel);
    }

    /**
     * 解析生效通道：优先显式通道；未上报时按平台推断 (ios -> apns)。
     * 历史上所有老客户端 (iOS) 只上报 deviceToken，因此完全未知时兜底为 APNS 保持兼容。
     */
    public PushChannel effectiveChannel() {
        PushChannel explicit = explicitChannel();
        if (explicit != null) {
            return explicit;
        }
        if ("android".equals(devicePlatform)) {
            // Android 但未上报通道：无法路由，不能误发 APNs
            return null;
        }
        return PushChannel.APNS;
    }
}
