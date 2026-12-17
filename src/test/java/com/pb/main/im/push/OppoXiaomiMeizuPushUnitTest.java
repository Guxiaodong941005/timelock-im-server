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
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OPPO / 小米 / 魅族三个发送端的协议级单测。全程不联网。
 */
@RunWith(MockitoJUnitRunner.class)
public class OppoXiaomiMeizuPushUnitTest {

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private SessionManager sessionManager;

    private static final String TOKEN = "vendor-device-token-1234567890";

    private VendorPushMessage message() {
        return new VendorPushMessage(TOKEN, "新消息通知", "测试正文", "conv_1_2", 1);
    }

    // ---------- OPPO ----------

    @Test
    public void oppoAuthSignAndUnicastFlow() {
        OppoPushService service = new OppoPushService();
        ReflectionTestUtils.setField(service, "appKey", "oppo-app-key");
        ReflectionTestUtils.setField(service, "masterSecret", "oppo-master-secret");
        ReflectionTestUtils.setField(service, "channelId", "im_chat");
        ReflectionTestUtils.setField(service, "apiBase", "https://api.push.oppomobile.com");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    JSONObject resp = new JSONObject();
                    if (url.contains("/server/v1/auth")) {
                        resp.put("code", 0);
                        JSONObject data = new JSONObject();
                        data.put("auth_token", "oppo-token");
                        resp.put("data", data);
                    } else {
                        resp.put("code", 0);
                    }
                    return resp;
                });

        service.sendPush(message());
        service.sendPush(message());

        // 鉴权一次：sign 为 sha256 hex (64 位)
        verify(restTemplate, times(1)).postForObject(ArgumentMatchers.contains("/server/v1/auth"),
                ArgumentMatchers.<HttpEntity<?>>argThat(entity -> {
                    Object body = entity.getBody();
                    if (!(body instanceof MultiValueMap)) {
                        return false;
                    }
                    MultiValueMap form = (MultiValueMap) body;
                    Object sign = form.getFirst("sign");
                    return sign != null && sign.toString().length() == 64
                            && "oppo-app-key".equals(String.valueOf(form.getFirst("app_key")));
                }), eq(JSONObject.class), any(Object[].class));

        // 单推报文：message JSON 内 target_type=2，header 带 auth_token
        verify(restTemplate, times(2)).postForObject(ArgumentMatchers.contains("unicast"),
                ArgumentMatchers.<HttpEntity<?>>argThat(entity -> {
                    Object body = entity.getBody();
                    if (!(body instanceof MultiValueMap)) {
                        return false;
                    }
                    MultiValueMap form = (MultiValueMap) body;
                    Object messageJson = form.getFirst("message");
                    if (messageJson == null) {
                        return false;
                    }
                    JSONObject parsed = JSONObject.parseObject(messageJson.toString());
                    return parsed.getIntValue("target_type") == 2
                            && TOKEN.equals(parsed.getString("target_value"))
                            && parsed.getJSONObject("notification") != null
                            && "im_chat".equals(parsed.getJSONObject("notification").getString("channel_id"))
                            && "oppo-token".equals(entity.getHeaders().getFirst("auth_token"));
                }), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void oppoInvalidRegistrationRemovesBinding() {
        OppoPushService service = new OppoPushService();
        ReflectionTestUtils.setField(service, "appKey", "k");
        ReflectionTestUtils.setField(service, "masterSecret", "s");
        ReflectionTestUtils.setField(service, "channelId", "");
        ReflectionTestUtils.setField(service, "apiBase", "https://api.push.oppomobile.com");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    JSONObject resp = new JSONObject();
                    if (url.contains("/server/v1/auth")) {
                        resp.put("code", 0);
                        JSONObject data = new JSONObject();
                        data.put("auth_token", "oppo-token");
                        resp.put("data", data);
                    } else {
                        resp.put("code", 10000);
                    }
                    return resp;
                });

        service.sendPush(message());
        verify(sessionManager, times(1)).forgetDeviceToken(TOKEN);
    }

    // ---------- 小米 ----------

    @Test
    public void xiaomiSendsFormWithKeyAuth() {
        XiaomiPushService service = new XiaomiPushService();
        ReflectionTestUtils.setField(service, "appSecret", "mi-secret");
        ReflectionTestUtils.setField(service, "packageName", "com.timelock.demo");
        ReflectionTestUtils.setField(service, "channelId", "chat");
        ReflectionTestUtils.setField(service, "intentUri", "");
        ReflectionTestUtils.setField(service, "timeToLiveMs", 86400000L);
        ReflectionTestUtils.setField(service, "sendUrl", "https://api.xmpush.xiaomi.com/v3/message/regid");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    JSONObject resp = new JSONObject();
                    resp.put("result", "ok");
                    resp.put("code", 0);
                    return resp;
                });

        service.sendPush(message());

        verify(restTemplate, times(1)).postForObject(ArgumentMatchers.contains("v3/message/regid"),
                ArgumentMatchers.<HttpEntity<?>>argThat(entity -> {
                    Object body = entity.getBody();
                    if (!(body instanceof MultiValueMap)) {
                        return false;
                    }
                    MultiValueMap form = (MultiValueMap) body;
                    return TOKEN.equals(String.valueOf(form.getFirst("registration_id")))
                            && "com.timelock.demo".equals(String.valueOf(form.getFirst("restricted_package_name")))
                            && "chat".equals(String.valueOf(form.getFirst("extra.channel_id")))
                            && "0".equals(String.valueOf(form.getFirst("pass_through")))
                            && ("key=mi-secret").equals(entity.getHeaders().getFirst("Authorization"));
                }), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void xiaomiUnavailableWithoutCredentials() {
        XiaomiPushService service = new XiaomiPushService();
        ReflectionTestUtils.setField(service, "appSecret", "");
        ReflectionTestUtils.setField(service, "packageName", "");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.init();

        org.junit.Assert.assertFalse(service.isAvailable());
        service.sendPush(message());
        verify(restTemplate, never()).postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class));
    }

    // ---------- 魅族 ----------

    @Test
    public void meizuSendsSignedForm() {
        MeizuPushService service = new MeizuPushService();
        ReflectionTestUtils.setField(service, "appId", "10000");
        ReflectionTestUtils.setField(service, "appSecret", "mz-secret");
        ReflectionTestUtils.setField(service, "apiBase", "https://server-api-mzups.meizu.com");
        ReflectionTestUtils.setField(service, "sendPath", "/ups/api/server/push/varnished/pushByPushId");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    JSONObject resp = new JSONObject();
                    resp.put("code", "200");
                    JSONObject value = new JSONObject();
                    value.put("msgId", "UPSDEV_mock");
                    resp.put("value", value);
                    return resp;
                });

        service.sendPush(message());

        verify(restTemplate, times(1)).postForObject(ArgumentMatchers.contains("varnished/pushByPushId"),
                ArgumentMatchers.<HttpEntity<?>>argThat(entity -> {
                    Object body = entity.getBody();
                    if (!(body instanceof MultiValueMap)) {
                        return false;
                    }
                    MultiValueMap form = (MultiValueMap) body;
                    Object sign = form.getFirst("sign");
                    Object messageJson = form.getFirst("messageJson");
                    return sign != null && sign.toString().length() == 32
                            && TOKEN.equals(String.valueOf(form.getFirst("pushIds")))
                            && "10000".equals(String.valueOf(form.getFirst("appId")))
                            && messageJson != null && messageJson.toString().contains("noticeBarInfo");
                }), eq(JSONObject.class), any(Object[].class));
    }

    @Test
    public void meizuInvalidPushIdRemovesBinding() {
        MeizuPushService service = new MeizuPushService();
        ReflectionTestUtils.setField(service, "appId", "10000");
        ReflectionTestUtils.setField(service, "appSecret", "mz-secret");
        ReflectionTestUtils.setField(service, "apiBase", "https://server-api-mzups.meizu.com");
        ReflectionTestUtils.setField(service, "sendPath", "/ups/api/server/push/varnished/pushByPushId");
        ReflectionTestUtils.setField(service, "sessionManager", sessionManager);
        service.setRestTemplate(restTemplate);
        service.init();

        when(restTemplate.postForObject(anyString(), any(HttpEntity.class), eq(JSONObject.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    JSONObject resp = new JSONObject();
                    resp.put("code", "200");
                    JSONObject value = new JSONObject();
                    value.put("msgId", "UPSDEV_mock");
                    value.put(TOKEN, 110002);
                    resp.put("value", value);
                    return resp;
                });

        service.sendPush(message());
        verify(sessionManager, times(1)).forgetDeviceToken(TOKEN);
    }
}
