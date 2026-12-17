package com.pb.main.im.push;

import org.junit.Assert;
import org.junit.Test;

/**
 * 推送通道枚举解析单测：大小写、空白、别名、非法值、平台归一
 */
public class PushChannelUnitTest {

    @Test
    public void parseExactWireNames() {
        Assert.assertEquals(PushChannel.HUAWEI, PushChannel.fromChannelName("huawei"));
        Assert.assertEquals(PushChannel.XIAOMI, PushChannel.fromChannelName("xiaomi"));
        Assert.assertEquals(PushChannel.OPPO, PushChannel.fromChannelName("oppo"));
        Assert.assertEquals(PushChannel.VIVO, PushChannel.fromChannelName("vivo"));
        Assert.assertEquals(PushChannel.HONOR, PushChannel.fromChannelName("honor"));
        Assert.assertEquals(PushChannel.MEIZU, PushChannel.fromChannelName("meizu"));
        Assert.assertEquals(PushChannel.APNS, PushChannel.fromChannelName("apns"));
    }

    @Test
    public void parseCaseInsensitiveAndTrimmed() {
        Assert.assertEquals(PushChannel.HUAWEI, PushChannel.fromChannelName("  HUAWEI "));
        Assert.assertEquals(PushChannel.XIAOMI, PushChannel.fromChannelName("XiaoMi"));
    }

    @Test
    public void parseAliases() {
        Assert.assertEquals(PushChannel.XIAOMI, PushChannel.fromChannelName("mipush"));
        Assert.assertEquals(PushChannel.HUAWEI, PushChannel.fromChannelName("hms"));
        Assert.assertEquals(PushChannel.MEIZU, PushChannel.fromChannelName("flyme"));
    }

    @Test
    public void unknownAndEmptyReturnNull() {
        Assert.assertNull(PushChannel.fromChannelName(null));
        Assert.assertNull(PushChannel.fromChannelName(""));
        Assert.assertNull(PushChannel.fromChannelName("   "));
        Assert.assertNull(PushChannel.fromChannelName("fcm"));
        Assert.assertNull(PushChannel.fromChannelName("jpush"));
    }

    @Test
    public void platformNormalization() {
        Assert.assertEquals("ios", PushChannel.normalizePlatform("iOS"));
        Assert.assertEquals("android", PushChannel.normalizePlatform(" Android "));
        Assert.assertNull(PushChannel.normalizePlatform("windows"));
        Assert.assertNull(PushChannel.normalizePlatform(null));
    }

    @Test
    public void bindingEffectiveChannel() {
        // 显式通道优先
        DevicePushBinding huawei = new DevicePushBinding("token123456", "android", "huawei");
        Assert.assertEquals(PushChannel.HUAWEI, huawei.effectiveChannel());

        // iOS 无显式通道 -> apns
        DevicePushBinding ios = new DevicePushBinding("token123456", "ios", null);
        Assert.assertEquals(PushChannel.APNS, ios.effectiveChannel());

        // 完全无平台/通道 (老客户端) -> 兼容兜底 apns
        DevicePushBinding legacy = new DevicePushBinding("token123456", null, null);
        Assert.assertEquals(PushChannel.APNS, legacy.effectiveChannel());

        // android 但通道未知 -> null，绝不误发 apns
        DevicePushBinding androidUnknown = new DevicePushBinding("token123456", "android", null);
        Assert.assertNull(androidUnknown.effectiveChannel());

        DevicePushBinding androidBadChannel = new DevicePushBinding("token123456", "android", "fcm");
        Assert.assertNull(androidBadChannel.effectiveChannel());
    }
}
