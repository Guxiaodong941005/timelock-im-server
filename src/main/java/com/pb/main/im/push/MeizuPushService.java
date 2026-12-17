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
import java.util.Map;
import java.util.TreeMap;

/**
 * 魅族 Flyme 推送服务端发送端 (UPS 通知栏消息 pushId 单推)。
 * 签名：参数按名升序拼接 key=value 后追加 appSecret，取 MD5 (32 位小写)。
 * 发送：POST {api-base}/ups/api/server/push/varnished/pushByPushId (form-urlencoded)
 * 说明：魅族端点随 UPS 平台升级有调整，api-base/接口路径可通过配置覆盖，接入时以魅族控制台最新文档为准。
 */
@Service
public class MeizuPushService extends AbstractVendorPushService {

    @Value("${im.push.meizu.app-id:}")
    private String appId;

    @Value("${im.push.meizu.app-secret:}")
    private String appSecret;

    @Value("${im.push.meizu.api-base:https://server-api-mzups.meizu.com}")
    private String apiBase;

    @Value("${im.push.meizu.send-path:/ups/api/server/push/varnished/pushByPushId}")
    private String sendPath;

    private volatile boolean available = false;

    @PostConstruct
    public void init() {
        available = StringUtil.isNotEmpty(appId) && StringUtil.isNotEmpty(appSecret);
        if (available) {
            log.info(">>> 魅族推送通道已启用 (appId={})", appId);
        } else {
            log.info(">>> 魅族推送通道未配置 (im.push.meizu.app-id/app-secret)，该通道推送将跳过");
        }
    }

    @Override
    public String channel() {
        return PushChannel.MEIZU.wireName();
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    /** 魅族无独立鉴权流程，每次请求随签名 */
    @Override
    protected AuthTokenResult fetchAuthToken() {
        return null;
    }

    @Override
    public void sendPush(VendorPushMessage message) {
        if (!available || message == null || StringUtil.isEmpty(message.getDeviceToken())) {
            return;
        }
        try {
            JSONObject response = doSend(message);
            handleSendResponse(message, response);
        } catch (Exception e) {
            log.warn("魅族推送发送异常: {}, deviceToken={}", e.getMessage(), maskToken(message.getDeviceToken()));
        }
    }

    private JSONObject doSend(VendorPushMessage message) {
        JSONObject noticeBar = new JSONObject();
        noticeBar.put("noticeBarTitle", truncateTitle(message.getTitle()));
        noticeBar.put("noticeBarContent", truncateBody(message.getBody()));

        JSONObject clickTypeInfo = new JSONObject();
        // 0：打开应用
        clickTypeInfo.put("clickType", 0);

        JSONObject pushTimeInfo = new JSONObject();
        pushTimeInfo.put("offLine", 1);
        pushTimeInfo.put("validTime", 24);

        JSONObject messageJson = new JSONObject();
        messageJson.put("noticeBarInfo", noticeBar);
        messageJson.put("clickTypeInfo", clickTypeInfo);
        messageJson.put("pushTimeInfo", pushTimeInfo);

        Map<String, String> params = new TreeMap<>();
        params.put("appId", appId.trim());
        params.put("pushIds", message.getDeviceToken().trim());
        params.put("messageJson", messageJson.toJSONString());
        String sign = sign(params, appSecret.trim());

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            form.add(entry.getKey(), entry.getValue());
        }
        form.add("sign", sign);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        return restTemplate().postForObject(apiBase + sendPath, new HttpEntity<>(form, headers), JSONObject.class);
    }

    /**
     * 魅族响应：code "200" 成功。value 内以 pushId 为 key 的映射仅返回非法 pushId，
     * 110002 pushId 无效 / 110003 pushId 非法 -> 摘除该 token。
     */
    void handleSendResponse(VendorPushMessage message, JSONObject response) {
        if (response == null) {
            log.warn("魅族推送无响应体: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        String code = response.getString("code");
        if (!"200".equals(code)) {
            log.warn("魅族推送失败: code={}, message={}, deviceToken={}", code, response.getString("message"),
                    maskToken(message.getDeviceToken()));
            return;
        }
        JSONObject value = response.getJSONObject("value");
        if (value != null) {
            for (Map.Entry<String, Object> entry : value.entrySet()) {
                if ("msgId".equals(entry.getKey()) || !(entry.getValue() instanceof Number)) {
                    continue;
                }
                int targetCode = ((Number) entry.getValue()).intValue();
                if (targetCode == 110002 || targetCode == 110003) {
                    forgetDeviceToken(message.getDeviceToken(), "meizu code=" + targetCode);
                    return;
                }
            }
        }
        log.debug("魅族推送成功: deviceToken={}", maskToken(message.getDeviceToken()));
    }

    /**
     * 魅族签名规范：参数按名升序以 key=value 拼接，末尾追加 appSecret，MD5 (32 位小写)
     */
    static String sign(Map<String, String> paramMap, String secret) {
        Map<String, String> sorted = new TreeMap<>(paramMap);
        StringBuilder base = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            base.append(entry.getKey()).append("=").append(entry.getValue());
        }
        base.append(secret);
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] hash = digest.digest(base.toString().getBytes(StandardCharsets.UTF_8));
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
