package com.pb.main.im.push;

import com.pb.main.util.StringUtil;

import java.util.Locale;

/**
 * 离线推送通道枚举。wire 名称为客户端 AUTH 上报与服务端配置使用的稳定标识，全小写。
 * APNS 属于 iOS 平台，其余均为国内 Android 厂商通道。
 */
public enum PushChannel {

    APNS("apns", "ios"),
    HUAWEI("huawei", "android"),
    XIAOMI("xiaomi", "android"),
    OPPO("oppo", "android"),
    VIVO("vivo", "android"),
    HONOR("honor", "android"),
    MEIZU("meizu", "android");

    private final String wireName;
    private final String platform;

    PushChannel(String wireName, String platform) {
        this.wireName = wireName;
        this.platform = platform;
    }

    public String wireName() {
        return wireName;
    }

    public String platform() {
        return platform;
    }

    /**
     * 宽容解析通道名：去空白、小写、常见别名归一。无法识别返回 null。
     */
    public static PushChannel fromChannelName(String raw) {
        String normalized = normalizeChannelName(raw);
        if (normalized == null) {
            return null;
        }
        for (PushChannel channel : values()) {
            if (channel.wireName.equals(normalized)) {
                return channel;
            }
        }
        return null;
    }

    /**
     * 归一化通道名，未识别时同样返回归一后的小写串 (交由调用方判断是否支持)
     */
    public static String normalizeChannelName(String raw) {
        if (StringUtil.isEmpty(raw)) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        // 常见别名归一：客户端上报口径以枚举 wire 名称为准
        if ("mi".equals(normalized) || "mipush".equals(normalized)) {
            return XIAOMI.wireName;
        }
        if ("hms".equals(normalized) || "hw".equals(normalized)) {
            return HUAWEI.wireName;
        }
        if ("flyme".equals(normalized) || "mz".equals(normalized)) {
            return MEIZU.wireName;
        }
        return normalized;
    }

    /**
     * 归一化平台名：仅接受 ios/android，其他返回 null
     */
    public static String normalizePlatform(String raw) {
        if (StringUtil.isEmpty(raw)) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return ("ios".equals(normalized) || "android".equals(normalized)) ? normalized : null;
    }
}
