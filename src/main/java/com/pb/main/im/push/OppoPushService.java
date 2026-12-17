package com.pb.main.im.push;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.util.StringUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import javax.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * OPPO PUSH 服务端发送端 (单推通知栏消息)。
 * 鉴权：POST /server/v1/auth，sign = sha256hex(appKey + timestamp + masterSecret)，返回 auth_token (24h)
 * 发送：POST /server/v1/message/notification/unicast，auth_token 经 HTTP Header 传递
 */
@Service
public class OppoPushService extends AbstractVendorPushService {

    @Value("${im.push.oppo.app-key:}")
    private String appKey;

    @Value("${im.push.oppo.master-secret:}")
    private String masterSecret;

    /** OPPO 通知渠道 channel id (ColorOS 3.0+ 必需，需在客户端创建同名渠道)，留空不携带 */
    @Value("${im.push.oppo.channel-id:}")
    private String channelId;

    @Value("${im.push.oppo.api-base:https://api.push.oppomobile.com}")
    private String apiBase;

    private volatile boolean available = false;

    @PostConstruct
    public void init() {
        available = StringUtil.isNotEmpty(appKey) && StringUtil.isNotEmpty(masterSecret);
        if (available) {
            log.info(">>> OPPO 推送通道已启用 (appKey={}***)", appKey.length() > 4 ? appKey.substring(0, 4) : "***");
        } else {
            log.info(">>> OPPO 推送通道未配置 (im.push.oppo.app-key/master-secret)，该通道推送将跳过");
        }
    }

    @Override
    public String channel() {
        return PushChannel.OPPO.wireName();
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    protected AuthTokenResult fetchAuthToken() {
        try {
            long timestamp = System.currentTimeMillis();
            String sign = sha256Hex(appKey.trim() + timestamp + masterSecret.trim());

            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("app_key", appKey.trim());
            form.add("timestamp", String.valueOf(timestamp));
            form.add("sign", sign);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            JSONObject response = restTemplate().postForObject(apiBase + "/server/v1/auth", new HttpEntity<>(form, headers), JSONObject.class);
            if (response == null || response.getIntValue("code") != 0) {
                log.warn("OPPO 推送鉴权失败: code={}, message={}", response == null ? "null" : response.getString("code"),
                        response == null ? "" : response.getString("message"));
                return null;
            }
            JSONObject data = response.getJSONObject("data");
            String token = data != null ? data.getString("auth_token") : null;
            if (StringUtil.isEmpty(token)) {
                log.warn("OPPO 推送鉴权失败: 响应缺少 auth_token");
                return null;
            }
            // auth_token 有效期默认 24 小时
            return new AuthTokenResult(token, 24 * 3600);
        } catch (Exception e) {
            log.warn("OPPO 推送鉴权异常: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void sendPush(VendorPushMessage message) {
        if (!available || message == null || StringUtil.isEmpty(message.getDeviceToken())) {
            return;
        }
        String authToken = obtainAuthToken();
        if (authToken == null) {
            log.warn("OPPO 推送跳过: 鉴权令牌不可用, deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        try {
            JSONObject response = doSend(message, authToken);
            handleSendResponse(message, authToken, response);
        } catch (Exception e) {
            log.warn("OPPO 推送发送异常: {}, deviceToken={}", e.getMessage(), maskToken(message.getDeviceToken()));
        }
    }

    private JSONObject doSend(VendorPushMessage message, String authToken) {
        JSONObject notification = new JSONObject();
        notification.put("title", truncateTitle(message.getTitle()));
        notification.put("content", truncateBody(message.getBody()));
        // 点击动作：0 启动应用
        notification.put("click_action_type", 0);
        if (StringUtil.isNotEmpty(channelId)) {
            notification.put("channel_id", channelId.trim());
        }

        JSONObject messageJson = new JSONObject();
        messageJson.put("target_type", 2);
        messageJson.put("target_value", message.getDeviceToken().trim());
        messageJson.put("notification", notification);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("message", messageJson.toJSONString());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.set("auth_token", authToken);

        return restTemplate().postForObject(apiBase + "/server/v1/message/notification/unicast",
                new HttpEntity<>(form, headers), JSONObject.class);
    }

    /**
     * OPPO 返回码：
     * - 0 成功
     * - 11 Invalid AuthToken -> 废弃缓存令牌
     * - 10000 Invalid Registration_id -> 摘除该 token
     */
    void handleSendResponse(VendorPushMessage message, String authToken, JSONObject response) {
        if (response == null) {
            log.warn("OPPO 推送无响应体: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        int code = response.getIntValue("code");
        if (code == 0) {
            log.debug("OPPO 推送成功: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        if (code == 11) {
            invalidateAuthToken(authToken);
            log.warn("OPPO 推送鉴权令牌失效, 下条消息将重新鉴权");
            return;
        }
        if (code == 10000) {
            forgetDeviceToken(message.getDeviceToken(), "oppo code=10000");
            return;
        }
        log.warn("OPPO 推送失败: code={}, message={}, deviceToken={}", code, response.getString("message"),
                maskToken(message.getDeviceToken()));
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }
}
