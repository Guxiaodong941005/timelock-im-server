package com.pb.main.im.push;

import com.pb.main.im.session.SessionManager;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 离线推送给路由单测：iOS/APNs 兜底、Android 厂商通道分发、未知通道拒绝误发 APNs。
 */
@RunWith(MockitoJUnitRunner.class)
public class ImPushRouterUnitTest {

    @Mock
    private SessionManager sessionManager;

    @Mock
    private ApnsPushService apnsPushService;

    @Mock
    private VendorPushService huaweiVendor;

    private ImPushRouter router;

    private static final String USER = "10001";
    private static final String TOKEN = "device-token-12345678901234567890";

    @Before
    public void setUp() {
        router = new ImPushRouter();
        ReflectionTestUtils.setField(router, "sessionManager", sessionManager);
        ReflectionTestUtils.setField(router, "apnsPushService", apnsPushService);
        when(huaweiVendor.channel()).thenReturn("huawei");
        when(huaweiVendor.isAvailable()).thenReturn(true);
        ReflectionTestUtils.setField(router, "vendorServices", Collections.singletonList(huaweiVendor));
    }

    private void bind(String platform, String channel) {
        when(sessionManager.getDevicePushBinding(USER)).thenReturn(new DevicePushBinding(TOKEN, platform, channel));
    }

    @Test
    public void legacyIosClientFallsBackToApns() {
        bind(null, null);
        when(apnsPushService.isClientAvailable()).thenReturn(true);

        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);

        verify(apnsPushService).sendPushNotification(eq(TOKEN), anyString(), anyString(), anyString(), anyInt());
        verify(huaweiVendor, never()).sendPush(any());
    }

    @Test
    public void explicitIosPlatformRoutesToApns() {
        bind("ios", null);
        when(apnsPushService.isClientAvailable()).thenReturn(true);

        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);

        verify(apnsPushService).sendPushNotification(eq(TOKEN), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    public void huaweiChannelRoutesToVendor() {
        bind("android", "huawei");

        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);

        // 厂商发送经线程池异步执行
        verify(huaweiVendor, timeout(3000)).sendPush(any(VendorPushMessage.class));
        verify(apnsPushService, never()).sendPushNotification(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    public void androidWithoutChannelNeverFallsToApns() {
        bind("android", null);

        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);

        verify(apnsPushService, never()).sendPushNotification(anyString(), anyString(), anyString(), anyString(), anyInt());
        verify(huaweiVendor, never()).sendPush(any());
    }

    @Test
    public void unconfiguredChannelSkipsSilently() {
        // vivo 通道未注册任何实现
        bind("android", "vivo");

        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);

        verify(apnsPushService, never()).sendPushNotification(anyString(), anyString(), anyString(), anyString(), anyInt());
        verify(huaweiVendor, never()).sendPush(any());
    }

    @Test
    public void noBindingSkips() {
        when(sessionManager.getDevicePushBinding(USER)).thenReturn(null);
        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);
        verify(apnsPushService, never()).sendPushNotification(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    public void availabilityReflectsChannelReadiness() {
        bind("android", "huawei");
        org.junit.Assert.assertTrue(router.isOfflinePushAvailable(USER));

        bind("android", "oppo");
        org.junit.Assert.assertFalse(router.isOfflinePushAvailable(USER));

        bind(null, null);
        when(apnsPushService.isClientAvailable()).thenReturn(true);
        org.junit.Assert.assertTrue(router.isOfflinePushAvailable(USER));
    }

    @Test
    public void apnsUnavailableSkipsSend() {
        bind(null, null);
        when(apnsPushService.isClientAvailable()).thenReturn(false);

        router.sendOfflinePush(USER, "新消息通知", "hi", "conv", 1);

        verify(apnsPushService, never()).sendPushNotification(anyString(), anyString(), anyString(), anyString(), anyInt());
    }
}
