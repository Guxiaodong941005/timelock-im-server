package com.pb.main.im.push;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.session.SessionManager;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.HttpEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * vivo 推送发送端单测：MD5 鉴权、单推报文、invalidUser 摘除、authToken 失效重鉴权。全程不联网。
 */
@RunWith(MockitoJUnitRunner.class)
public class VivoPushServiceUnitTest {

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private SessionManager sessionManager;

    private VivoPushService service;

    private static final String REG_ID = "15638535410301000000001";

    @Before
    public void setUp() {
        service = new VivoPushService();
        ReflectionTestUtils.setField(service, "appId", "10004");
        ReflectionTestUtils.setField(service, "appKey", "app-key-demo");
        ReflectionTestUtils.setField(service, "appSecret", "app-secret-demo");
        ReflectionTestUtils.setField(service, "classification", "1");
        ReflectionTestUtils.setField(service, "apiBase", "https://api-push.vivo.com.cn");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if (url.contains("/message/auth")) {
                        JSONObject auth = new JSONObject();
                        auth.put("result", 0);
                        auth.put("authToken", "mock-vivo-token");
                        return auth;
                    }
                    JSONObject ok = new JSONObject();
                    ok.put("result", 0);
                    ok.put("taskId", "task-1");
                    return ok;
                });
    }

    private VendorPushMessage message() {
        return new VendorPushMessage(REG_ID, "新消息通知", "你好", "conv_1_2", 1);
    }

    @Test
    public void sendSuccessUsesAuthHeaderAndCachesToken() {
        service.sendPush(message());
        service.sendPush(message());

        verify(restTemplate, times(1)).postForObject(ArgumentMatchers.contains("/message/auth"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class));
        verify(restTemplate, times(2)).postForObject(ArgumentMatchers.contains("/message/send"),
                ArgumentMatchers.argThat(entity -> {
                    if (!(entity instanceof HttpEntity)) {
                        return false;
                    }
                    HttpEntity<?> httpEntity = (HttpEntity<?>) entity;
                    String body = String.valueOf(httpEntity.getBody());
                    return body.contains(REG_ID)
                            && body.contains("\"skipType\":1")
                            && body.contains("\"classification\":1")
                            && body.contains("conv_1_2")
                            && body.contains("requestId")
                            && "mock-vivo-token".equals(httpEntity.getHeaders().getFirst("authToken"));
                }), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void authRequestBodyHasMd5Sign() {
        service.sendPush(message());
        verify(restTemplate, times(1)).postForObject(ArgumentMatchers.contains("/message/auth"),
                ArgumentMatchers.argThat(entity -> {
                    if (!(entity instanceof HttpEntity)) {
                        return false;
                    }
                    String body = String.valueOf(((HttpEntity<?>) entity).getBody());
                    // 签名字段存在且为 32 位小写 md5
                    JSONObject json = JSONObject.parseObject(body);
                    String sign = json.getString("sign");
                    return sign != null && sign.length() == 32 && sign.equals(sign.toLowerCase())
                            && json.containsKey("timestamp") && "app-key-demo".equals(json.getString("appKey"));
                }), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void invalidRegIdRemovesBinding() {
        when(restTemplate.postForObject(ArgumentMatchers.contains("/message/send"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class))).thenAnswer(invocation -> {
            JSONObject fail = new JSONObject();
            fail.put("result", 10302);
            JSONObject invalidUser = new JSONObject();
            invalidUser.put("status", 2);
            invalidUser.put("userid", REG_ID);
            fail.put("invalidUser", invalidUser);
            return fail;
        });

        service.sendPush(message());
        verify(sessionManager, times(1)).forgetDeviceToken(REG_ID);
    }

    @Test
    public void expiredAuthTokenTriggersReauth() {
        final boolean[] expired = {true};
        when(restTemplate.postForObject(ArgumentMatchers.contains("/message/send"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class))).thenAnswer(invocation -> {
            JSONObject resp = new JSONObject();
            resp.put("result", expired[0] ? 10000 : 0);
            return resp;
        });

        service.sendPush(message());
        expired[0] = false;
        service.sendPush(message());

        verify(restTemplate, times(2)).postForObject(ArgumentMatchers.contains("/message/auth"),
                any(HttpEntity.class), eq(JSONObject.class), any(Object[].class));
    }
}
