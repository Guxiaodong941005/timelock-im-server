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
import java.util.Collections;

/**
 * 荣耀推送服务端发送端。
 * 鉴权：POST https://iam.developer.honor.com/auth/token (form: grant_type/client_id/client_secret)
 * 发送：POST https://push-api.cloud.honor.com/api/v1/{appId}/sendMessage
 * 荣耀鉴权端点在官方文档中随版本调整过，token-url 可通过配置覆盖。
 */
@Service
public class HonorPushService extends AbstractVendorPushService {

    @Value("${im.push.honor.app-id:}")
    private String appId;

    @Value("${im.push.honor.client-id:}")
    private String clientId;

    @Value("${im.push.honor.client-secret:}")
    private String clientSecret;

    @Value("${im.push.honor.click-action-type:3}")
    private int clickActionType;

    @Value("${im.push.honor.click-action:}")
    private String clickAction;

    @Value("${im.push.honor.token-url:https://iam.developer.honor.com/auth/token}")
    private String tokenUrl;

    @Value("${im.push.honor.send-url:https://push-api.cloud.honor.com/api/v1/%s/sendMessage}")
    private String sendUrlPattern;

    private volatile boolean available = false;

    @PostConstruct
    public void init() {
        available = StringUtil.isNotEmpty(appId) && StringUtil.isNotEmpty(clientId) && StringUtil.isNotEmpty(clientSecret);
        if (available) {
            log.info(">>> 荣耀推送通道已启用 (appId={})", appId);
        } else {
            log.info(">>> 荣耀推送通道未配置 (im.push.honor.app-id/client-id/client-secret)，该通道推送将跳过");
        }
    }

    @Override
    public String channel() {
        return PushChannel.HONOR.wireName();
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    protected AuthTokenResult fetchAuthToken() {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", clientId.trim());
            form.add("client_secret", clientSecret.trim());

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            JSONObject response = restTemplate().postForObject(tokenUrl, new HttpEntity<>(form, headers), JSONObject.class);
            if (response == null || StringUtil.isEmpty(response.getString("access_token"))) {
                log.warn("荣耀推送鉴权失败: 响应缺少 access_token");
                return null;
            }
            return new AuthTokenResult(response.getString("access_token"), response.getLongValue("expires_in"));
        } catch (Exception e) {
            log.warn("荣耀推送鉴权异常: {}", e.getMessage());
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
            log.warn("荣耀推送跳过: 鉴权令牌不可用, deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        try {
            JSONObject response = doSend(message, authToken);
            handleSendResponse(message, authToken, response);
        } catch (Exception e) {
            log.warn("荣耀推送发送异常: {}, deviceToken={}", e.getMessage(), maskToken(message.getDeviceToken()));
        }
    }

    private JSONObject doSend(VendorPushMessage message, String authToken) {
        JSONObject notification = new JSONObject();
        notification.put("title", truncateTitle(message.getTitle()));
        notification.put("body", truncateBody(message.getBody()));
        JSONObject click = new JSONObject();
        click.put("type", clickActionType);
        if (clickActionType == 1 && StringUtil.isNotEmpty(clickAction)) {
            click.put("action", clickAction.trim());
        }
        notification.put("clickAction", click);

        JSONObject android = new JSONObject();
        android.put("notification", notification);

        JSONObject requestBody = new JSONObject();
        requestBody.put("android", android);
        requestBody.put("token", Collections.singletonList(message.getDeviceToken().trim()));
        if (StringUtil.isNotEmpty(message.getConversationId())) {
            JSONObject dataPayload = new JSONObject();
            dataPayload.put("convId", message.getConversationId());
            requestBody.put("data", dataPayload.toJSONString());
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", "Bearer " + authToken);
        headers.set("timestamp", String.valueOf(System.currentTimeMillis()));

        String url = String.format(sendUrlPattern, appId.trim());
        return restTemplate().postForObject(url, new HttpEntity<>(requestBody.toJSONString(), headers), JSONObject.class);
    }

    /**
     * 荣耀返回码与华为同源：成功 code 为 "0" 或含 success 语义字段；失败时按 msg 判别。
     * 荣耀文档未公开稳定的全量错误码表，这里只对明确的鉴权/token 失效做处理，其余告警。
     */
    void handleSendResponse(VendorPushMessage message, String authToken, JSONObject response) {
        if (response == null) {
            log.warn("荣耀推送无响应体: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        String code = response.getString("code");
        if ("0".equals(code) || "80000000".equals(code) || (response.containsKey("sendResult") && response.getBooleanValue("sendResult"))) {
            log.debug("荣耀推送成功: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        if ("80300007".equals(code) || "80100000".equals(code)) {
            forgetDeviceToken(message.getDeviceToken(), "honor code=" + code);
            return;
        }
        if ("80200003".equals(code) || "80200001".equals(code) || "401".equals(code)) {
            invalidateAuthToken(authToken);
            log.warn("荣耀推送鉴权令牌失效 (code={}), 下条消息将重新鉴权", code);
            return;
        }
        log.warn("荣耀推送失败: code={}, msg={}, deviceToken={}", code, response.getString("msg"), maskToken(message.getDeviceToken()));
    }
}
