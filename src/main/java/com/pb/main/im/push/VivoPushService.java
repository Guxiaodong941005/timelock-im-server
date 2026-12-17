package com.pb.main.im.push;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.util.StringUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * vivo 推送服务端发送端 (单推)。
 * 鉴权：POST /message/auth，sign = md5lower(appId + appKey + timestamp + appSecret)，返回 authToken (24h)
 * 发送：POST /message/send (JSON)，请求头携带 authToken
 */
@Service
public class VivoPushService extends AbstractVendorPushService {

    @Value("${im.push.vivo.app-id:}")
    private String appId;

    @Value("${im.push.vivo.app-key:}")
    private String appKey;

    @Value("${im.push.vivo.app-secret:}")
    private String appSecret;

    /**
     * 消息分类：0 运营消息，1 系统消息。IM 聊天应在 vivo 平台申请系统消息权限后填 1，
     * 未申请留空走默认运营配额 (量受订阅数限制)。
     */
    @Value("${im.push.vivo.classification:}")
    private String classification;

    @Value("${im.push.vivo.api-base:https://api-push.vivo.com.cn}")
    private String apiBase;

    private volatile boolean available = false;

    @PostConstruct
    public void init() {
        available = StringUtil.isNotEmpty(appId) && StringUtil.isNotEmpty(appKey) && StringUtil.isNotEmpty(appSecret);
        if (available) {
            log.info(">>> vivo 推送通道已启用 (appId={})", appId);
        } else {
            log.info(">>> vivo 推送通道未配置 (im.push.vivo.app-id/app-key/app-secret)，该通道推送将跳过");
        }
    }

    @Override
    public String channel() {
        return PushChannel.VIVO.wireName();
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    protected AuthTokenResult fetchAuthToken() {
        try {
            long timestamp = System.currentTimeMillis();
            String sign = md5Hex(appId.trim() + appKey.trim() + timestamp + appSecret.trim());

            JSONObject body = new JSONObject();
            putAppId(body, "appId");
            body.put("appKey", appKey.trim());
            body.put("timestamp", timestamp);
            body.put("sign", sign);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            JSONObject response = restTemplate().postForObject(apiBase + "/message/auth", new HttpEntity<>(body.toJSONString(), headers), JSONObject.class);
            if (response == null || response.getIntValue("result") != 0 || StringUtil.isEmpty(response.getString("authToken"))) {
                log.warn("vivo 推送鉴权失败: result={}, desc={}", response == null ? "null" : response.getString("result"),
                        response == null ? "" : response.getString("desc"));
                return null;
            }
            return new AuthTokenResult(response.getString("authToken"), 24 * 3600);
        } catch (Exception e) {
            log.warn("vivo 推送鉴权异常: {}", e.getMessage());
            return null;
        }
    }

    /** vivo 文档中 appId 为整型；配置非数字时按字符串兜底 */
    private void putAppId(JSONObject body, String key) {
        try {
            body.put(key, Long.parseLong(appId.trim()));
        } catch (NumberFormatException e) {
            body.put(key, appId.trim());
        }
    }

    @Override
    public void sendPush(VendorPushMessage message) {
        if (!available || message == null || StringUtil.isEmpty(message.getDeviceToken())) {
            return;
        }
        String authToken = obtainAuthToken();
        if (authToken == null) {
            log.warn("vivo 推送跳过: 鉴权令牌不可用, deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        try {
            JSONObject response = doSend(message, authToken);
            handleSendResponse(message, authToken, response);
        } catch (Exception e) {
            log.warn("vivo 推送发送异常: {}, deviceToken={}", e.getMessage(), maskToken(message.getDeviceToken()));
        }
    }

    private JSONObject doSend(VendorPushMessage message, String authToken) {
        JSONObject body = new JSONObject();
        putAppId(body, "appId");
        body.put("regId", message.getDeviceToken().trim());
        // 通知类型：4 响铃和振动 (聊天消息需要强提醒)
        body.put("notifyType", 4);
        body.put("title", truncateTitle(message.getTitle()));
        body.put("content", truncateBody(message.getBody()));
        // 点击跳转：1 打开 APP 首页
        body.put("skipType", 1);
        body.put("timeToLive", 86400);
        if (StringUtil.isNotEmpty(classification)) {
            try {
                body.put("classification", Integer.parseInt(classification.trim()));
            } catch (NumberFormatException e) {
                body.put("classification", 0);
            }
        }
        if (StringUtil.isNotEmpty(message.getConversationId())) {
            JSONObject customMap = new JSONObject();
            customMap.put("convId", message.getConversationId());
            body.put("clientCustomMap", customMap);
        }
        // requestId 全局唯一，用于 vivo 侧幂等去重
        body.put("requestId", UUID.randomUUID().toString().replace("-", ""));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("authToken", authToken);

        return restTemplate().postForObject(apiBase + "/message/send", new HttpEntity<>(body.toJSONString(), headers), JSONObject.class);
    }

    /**
     * vivo 返回码：
     * - result 0 成功
     * - 10000 authToken 失效 -> 废弃缓存令牌
     * - 10302 regId 不合法 (含 invalidUser：1 不存在/不属于本应用，2 卸载/解订阅) -> 摘除该 token
     */
    void handleSendResponse(VendorPushMessage message, String authToken, JSONObject response) {
        if (response == null) {
            log.warn("vivo 推送无响应体: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        int result = response.getIntValue("result");
        if (result == 0) {
            log.debug("vivo 推送成功: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        if (result == 10000) {
            invalidateAuthToken(authToken);
            log.warn("vivo 推送鉴权令牌失效, 下条消息将重新鉴权");
            return;
        }
        if (result == 10302 || response.containsKey("invalidUser")) {
            forgetDeviceToken(message.getDeviceToken(), "vivo result=10302");
            return;
        }
        log.warn("vivo 推送失败: result={}, desc={}, deviceToken={}", result, response.getString("desc"),
                maskToken(message.getDeviceToken()));
    }

    static String md5Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("当前 JDK 不支持 MD5", e);
        }
    }
}
