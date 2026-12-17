package com.pb.main.im.push;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.session.SessionManager;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.HttpEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 华为推送发送端单测：鉴权缓存、报文结构、失效 token 摘除、令牌过期重鉴权。全程不联网 (mock RestTemplate)。
 */
@RunWith(MockitoJUnitRunner.class)
public class HuaweiPushServiceUnitTest {

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private SessionManager sessionManager;

    private HuaweiPushService service;

    private static final String DEVICE_TOKEN = "huawei-push-token-1234567890abcdef";

    @Before
    public void setUp() {
        service = new HuaweiPushService();
        ReflectionTestUtils.setField(service, "clientId", "103998805");
        ReflectionTestUtils.setField(service, "clientSecret", "secret");
        ReflectionTestUtils.setField(service, "clickActionType", 3);
        ReflectionTestUtils.setField(service, "clickAction", "");
        ReflectionTestUtils.setField(service, "category", "");
        ReflectionTestUtils.setField(service, "tokenUrl", "https://oauth-login.cloud.huawei.com/oauth2/v3/token");
        ReflectionTestUtils.setField(service, "sendUrlPattern", "https://push-api.cloud.huawei.com/v1/%s/messages:send");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class))).thenAnswer(invocation -> {
            String url = invocation.getArgument(0);
            if (url.contains("oauth")) {
                JSONObject auth = new JSONObject();
                auth.put("access_token", "mock-access-token");
                auth.put("expires_in", 3600L);
                return auth;
            }
            JSONObject ok = new JSONObject();
            ok.put("code", "80000000");
            ok.put("msg", "success");
            return ok;
        });
    }

    private VendorPushMessage message() {
        return new VendorPushMessage(DEVICE_TOKEN, "新消息通知", "对方发来一条消息", "conv_1_2", 3);
    }

    @Test
    public void sendSuccessBuildsNotificationAndCachesToken() {
        service.sendPush(message());
        service.sendPush(message());

        // 鉴权只发生一次 (令牌缓存)；发送两次
        verify(restTemplate, times(1)).postForObject(org.mockito.ArgumentMatchers.contains("oauth2"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class));
        verify(restTemplate, times(2)).postForObject(org.mockito.ArgumentMatchers.contains("messages:send"),
                org.mockito.ArgumentMatchers.argThat(entity -> {
                    if (!(entity instanceof HttpEntity)) {
                        return false;
                    }
                    String body = String.valueOf(((HttpEntity<?>) entity).getBody());
                    HttpEntity<?> httpEntity = (HttpEntity<?>) entity;
                    return body.contains(DEVICE_TOKEN)
                            && body.contains("click_action")
                            && body.contains("conv_1_2")
                            && httpEntity.getHeaders().getFirst("Authorization") != null
                            && httpEntity.getHeaders().getFirst("Authorization").startsWith("Bearer ");
                }), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void invalidTokenResponseRemovesBinding() {
        when(restTemplate.postForObject(org.mockito.ArgumentMatchers.contains("messages:send"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class))).thenAnswer(invocation -> {
            JSONObject fail = new JSONObject();
            fail.put("code", "80300007");
            return fail;
        });

        service.sendPush(message());
        verify(sessionManager, times(1)).forgetDeviceToken(DEVICE_TOKEN);
    }

    @Test
    public void expiredAccessTokenInvalidatesCacheAndReauths() {
        final boolean[] expired = {true};
        when(restTemplate.postForObject(org.mockito.ArgumentMatchers.contains("messages:send"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class))).thenAnswer(invocation -> {
            JSONObject resp = new JSONObject();
            resp.put("code", expired[0] ? "80200003" : "80000000");
            return resp;
        });

        service.sendPush(message());
        expired[0] = false;
        service.sendPush(message());

        // 第一次失败后令牌被废弃，第二次发送重新鉴权
        verify(restTemplate, times(2)).postForObject(org.mockito.ArgumentMatchers.contains("oauth2"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void missingCredentialsDisableService() {
        HuaweiPushService unconfigured = new HuaweiPushService();
        ReflectionTestUtils.setField(unconfigured, "clientId", "");
        ReflectionTestUtils.setField(unconfigured, "clientSecret", "");
        ReflectionTestUtils.setField(unconfigured, "sessionManager", sessionManager);
        unconfigured.init();

        Assert.assertFalse(unconfigured.isAvailable());
        unconfigured.sendPush(message());
        verify(restTemplate, never()).postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class));
    }
}
